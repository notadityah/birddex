package com.birddex.app.ui.dex

import androidx.lifecycle.SavedStateHandle
import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.birds.BirdRepository
import com.birddex.app.data.network.ApiError
import com.birddex.app.data.network.ApiResult
import com.birddex.app.data.sightings.Sighting
import com.birddex.app.data.sightings.SightingRepository
import com.birddex.app.ui.auth.FakeAuthRepository
import com.birddex.app.ui.components.PhotoSaver
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DexViewModelTest {

    private class FakeBirdRepository : BirdRepository {
        val saved = MutableStateFlow<List<Bird>>(emptyList())
        var refreshResult: ApiResult<Unit> = ApiResult.Success(Unit)
        var refreshCalls = 0
        var refreshGate: CompletableDeferred<Unit>? = null
        override fun observeBirds() = saved
        override suspend fun refresh(): ApiResult<Unit> {
            refreshCalls++
            refreshGate?.await()
            return refreshResult
        }
    }

    private class FakeSightingRepository : SightingRepository {
        val saved = MutableStateFlow<List<Sighting>>(emptyList())
        var refreshResult: ApiResult<Unit> = ApiResult.Success(Unit)
        var refreshCalls = 0
        var actionResult: ApiResult<Unit> = ApiResult.Success(Unit)
        val setPublicCalls = mutableListOf<Pair<String, Boolean>>()
        val deleteCalls = mutableListOf<String>()
        /** When set, actions wait on it, so tests can look at the "busy" state mid-request. */
        var gate: CompletableDeferred<Unit>? = null
        override fun observeSightings() = saved
        override suspend fun refresh(): ApiResult<Unit> = refreshResult.also { refreshCalls++ }
        override suspend fun setPublic(id: String, isPublic: Boolean): ApiResult<Unit> {
            setPublicCalls += id to isPublic
            gate?.await()
            return actionResult
        }
        override suspend fun delete(id: String): ApiResult<Unit> {
            deleteCalls += id
            gate?.await()
            return actionResult
        }
        override suspend fun create(birdId: Int, notes: String?, isPublic: Boolean, photoJpeg: ByteArray) =
            ApiResult.Success(Unit)
        override suspend fun deleteAll() = ApiResult.Success(0)
    }

    private class FakePhotoSaver : SightingPhotoSaver {
        val calls = mutableListOf<Triple<String, String?, String>>()
        var result: Boolean = true
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun save(imageKey: String, imageUrl: String?, fileName: String): Boolean {
            calls += Triple(imageKey, imageUrl, fileName)
            gate?.await()
            return result
        }
    }

    private val birds = FakeBirdRepository()
    private val sightings = FakeSightingRepository()
    private val auth = FakeAuthRepository()
    private val photoSaver = FakePhotoSaver()
    private val savedState = SavedStateHandle()
    private val parrot = Bird(id = 1, name = "Australian King Parrot", scientificName = "Alisterus scapularis", slug = "australian_king_parrot")
    private val magpie = Bird(id = 2, name = "Australian Magpie", scientificName = "Gymnorhina tibicen", slug = "australian_magpie")

    private fun sighting(
        id: String,
        birdId: Int,
        imageKey: String? = null,
        imageUrl: String? = null,
    ) = Sighting(
        id = id,
        birdId = birdId,
        slug = "australian_king_parrot",
        birdName = "Australian King Parrot",
        imageKey = imageKey,
        imageUrl = imageUrl,
        createdAt = "2026-11-18T12:00:00Z",
    )

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(stateHandle: SavedStateHandle = savedState): DexViewModel =
        DexViewModel(birds, sightings, auth, photoSaver, stateHandle).also { vm ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        }

    @Test fun refreshesBothOnOpenAndShowsProgress() = runTest {
        birds.saved.value = listOf(parrot, magpie)
        sightings.saved.value = listOf(sighting("a", 1), sighting("b", 1))
        val vm = open()

        assertEquals(1, birds.refreshCalls)
        assertEquals(1, sightings.refreshCalls)
        with(vm.state.value) {
            assertTrue(cacheLoaded)
            assertEquals(2, totalCount)
            assertEquals(1, foundCount) // two parrot sightings = one species
            assertEquals(50, percent)
            assertEquals(listOf(parrot, magpie), visibleEntries.map { it.bird })
            assertNull(refreshError)
        }
    }

    @Test fun greetsTheSignedInUserOnly() = runTest {
        val vm = open()
        assertNull(vm.state.value.userName) // session not confirmed yet

        auth.state.value = SessionState.SignedIn(auth.user)
        assertEquals("Jane Doe", vm.state.value.userName)
    }

    @Test fun filterIsStoredAsStringAndSurvivesRecreation() = runTest {
        birds.saved.value = listOf(parrot, magpie)
        sightings.saved.value = listOf(sighting("a", 1))
        val vm = open()

        vm.setFilter(DexFilter.NotFound)
        assertEquals("NotFound", savedState.get<String>("dex_filter"))
        assertEquals(listOf(magpie), vm.state.value.visibleEntries.map { it.bird })

        // Same SavedStateHandle, e.g. after rotation or process death.
        assertEquals(DexFilter.NotFound, open().state.value.filter)
    }

    @Test fun unknownSavedFilterStringFallsBackToAll() = runTest {
        birds.saved.value = listOf(parrot, magpie)
        val corruptedState = SavedStateHandle(mapOf("dex_filter" to "RemovedFilter"))
        val vm = open(corruptedState)

        assertEquals(DexFilter.All, vm.state.value.filter)
        assertEquals(listOf(parrot, magpie), vm.state.value.visibleEntries.map { it.bird })
    }

    @Test fun offlineKeepsSavedBirdsAndReportsTheError() = runTest {
        birds.saved.value = listOf(parrot)
        birds.refreshResult = ApiResult.Failure(ApiError.Network)
        sightings.refreshResult = ApiResult.Failure(ApiError.Network)
        val vm = open()

        assertEquals(listOf(parrot), vm.state.value.entries.map { it.bird })
        assertEquals(ApiError.Network, vm.state.value.refreshError)
    }

    @Test fun refreshIgnoresConcurrentCallsWhileInFlight() = runTest {
        val gate = CompletableDeferred<Unit>()
        birds.refreshGate = gate
        val vm = open()

        assertTrue(vm.state.value.refreshing)
        vm.refresh() // double-tap while initial refresh is running
        assertEquals(1, birds.refreshCalls)
        assertEquals(1, sightings.refreshCalls)

        gate.complete(Unit)
        assertFalse(vm.state.value.refreshing)
    }

    // --- manage sightings ---

    private fun TestScope.messagesOf(vm: DexViewModel): MutableList<DexMessage> =
        mutableListOf<DexMessage>().also { list ->
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.messages.collect { list += it } }
        }

    @Test fun toggleSharedFlipsTheFlag() = runTest {
        val vm = open()
        val messages = messagesOf(vm)

        vm.toggleShared(sighting("a", 1).copy(publicValue = true))

        assertEquals(listOf("a" to false), sightings.setPublicCalls)
        assertTrue(messages.isEmpty()) // success is shown by the globe itself
    }

    @Test fun toggleSharedFailureIsReported() = runTest {
        sightings.actionResult = ApiResult.Failure(ApiError.Network)
        val vm = open()
        val messages = messagesOf(vm)

        vm.toggleShared(sighting("a", 1))

        assertEquals(listOf(DexMessage.ShareFailed), messages)
    }

    @Test fun deleteReportsTheOutcome() = runTest {
        val vm = open()
        val messages = messagesOf(vm)

        vm.delete(sighting("a", 1))
        sightings.actionResult = ApiResult.Failure(ApiError.Http(500, null))
        vm.delete(sighting("b", 1))

        assertEquals(listOf("a", "b"), sightings.deleteCalls)
        assertEquals(listOf(DexMessage.Deleted, DexMessage.DeleteFailed), messages)
    }

    @Test fun savePhotoDelegatesToPhotoSaverMarksBusyAndReportsOutcome() = runTest {
        val gate = CompletableDeferred<Unit>()
        photoSaver.gate = gate
        val vm = open()
        val messages = messagesOf(vm)
        val item = sighting("a", 1, imageKey = "images/u1/bird.jpg", imageUrl = "https://example.test/bird.jpg")
        val expectedDay = item.seenAt!!.atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val expectedName = PhotoSaver.fileName(item.slug, expectedDay, "images/u1/bird.jpg")

        vm.savePhoto(item)
        assertEquals(setOf("a"), vm.state.value.busySightingIds)
        vm.savePhoto(item) // ignored while in flight

        gate.complete(Unit)
        assertTrue(vm.state.value.busySightingIds.isEmpty())
        assertEquals(listOf(Triple("images/u1/bird.jpg", "https://example.test/bird.jpg", expectedName)), photoSaver.calls)
        assertEquals(listOf(DexMessage.PhotoSaved), messages)

        photoSaver.gate = null
        photoSaver.result = false
        vm.savePhoto(item)
        assertEquals(listOf(DexMessage.PhotoSaved, DexMessage.PhotoSaveFailed), messages)
    }

    @Test fun savePhotoIgnoresSightingWithoutImageKey() = runTest {
        val vm = open()
        val messages = messagesOf(vm)

        vm.savePhoto(sighting("a", 1, imageKey = null))

        assertTrue(photoSaver.calls.isEmpty())
        assertTrue(messages.isEmpty())
    }

    @Test fun savePhotoByIdFindsSightingAndSavesPhoto() = runTest {
        birds.saved.value = listOf(parrot)
        val item = sighting("a", 1, imageKey = "images/u1/bird.png", imageUrl = "https://example.test/bird.png")
        sightings.saved.value = listOf(item)
        val vm = open()
        val messages = messagesOf(vm)

        vm.savePhotoById("a")

        assertEquals(1, photoSaver.calls.size)
        assertEquals("images/u1/bird.png", photoSaver.calls.single().first)
        assertEquals(listOf(DexMessage.PhotoSaved), messages)
    }

    @Test fun busySightingIgnoresRepeatTaps() = runTest {
        val gate = CompletableDeferred<Unit>()
        sightings.gate = gate
        val vm = open()

        vm.toggleShared(sighting("a", 1))
        assertEquals(setOf("a"), vm.state.value.busySightingIds)
        vm.toggleShared(sighting("a", 1)) // double tap while the first request runs
        vm.delete(sighting("a", 1))
        vm.savePhoto(sighting("a", 1, imageKey = "images/u1/bird.jpg"))

        gate.complete(Unit)
        assertEquals(1, sightings.setPublicCalls.size)
        assertTrue(sightings.deleteCalls.isEmpty())
        assertTrue(photoSaver.calls.isEmpty())
        assertTrue(vm.state.value.busySightingIds.isEmpty())
    }

    @Test fun retryClearsTheErrorWhenItWorks() = runTest {
        sightings.refreshResult = ApiResult.Failure(ApiError.Http(500, "boom"))
        val vm = open()
        assertEquals(ApiError.Http(500, "boom"), vm.state.value.refreshError)

        sightings.refreshResult = ApiResult.Success(Unit)
        vm.refresh()

        assertEquals(2, sightings.refreshCalls)
        assertNull(vm.state.value.refreshError)
    }
}
