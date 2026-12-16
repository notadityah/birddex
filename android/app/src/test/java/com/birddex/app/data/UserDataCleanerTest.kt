package com.birddex.app.data

import com.birddex.app.data.auth.AuthUser
import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.detect.CameraTarget
import com.birddex.app.data.detect.DetectPhotoStore
import com.birddex.app.data.detect.ImportResult
import com.birddex.app.data.sightings.FakeSightingDao
import com.birddex.app.data.sightings.SightingDao
import com.birddex.app.data.sightings.SightingEntity
import com.birddex.app.ui.auth.FakeAuthRepository
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UserDataCleanerTest {

    private class RecordingPhotoStore : DetectPhotoStore {
        val clearedKeeps = mutableListOf<Set<File>>()
        override fun newCameraTarget(): CameraTarget = error("unused")
        override suspend fun importPicked(uri: String): ImportResult = error("unused")
        override fun delete(file: File) = Unit
        override fun deleteAllExcept(keep: Set<File>) {
            clearedKeeps += keep
        }
        override suspend fun deleteAllExceptIo(keep: Set<File>) {
            deleteAllExcept(keep)
        }
    }

    private val auth = FakeAuthRepository()
    private val dao = FakeSightingDao()
    private val photos = RecordingPhotoStore()
    private val row = SightingEntity("s1", 1, "australian_king_parrot", "Australian King Parrot", null, null, null, null, "2026-11-18T00:00:00Z", false)

    @Test fun wipesSightingsDetectPhotosAndImageCacheWhenSignedOut() = runTest {
        var imageCacheClears = 0
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(auth, dao, photos, backgroundScope, clearImageCache = { imageCacheClears++ })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        assertEquals(1, dao.rows.value.size) // signed in: kept
        assertTrue(photos.clearedKeeps.isEmpty())
        assertEquals(0, imageCacheClears)

        auth.state.value = SessionState.SignedOut // sign-out or expired session
        assertTrue(dao.rows.value.isEmpty())
        assertEquals(listOf(emptySet<File>()), photos.clearedKeeps)
        assertEquals(1, imageCacheClears)
    }

    @Test fun launchWithoutSessionWipesLeftoverData() = runTest {
        var imageCacheClears = 0
        dao.rows.value = listOf(row) // e.g. left from an account whose session expired offline
        auth.state.value = SessionState.SignedOut
        val cleaner = UserDataCleaner(auth, dao, photos, backgroundScope, clearImageCache = { imageCacheClears++ })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        assertTrue(dao.rows.value.isEmpty())
        assertEquals(listOf(emptySet<File>()), photos.clearedKeeps)
        assertEquals(1, imageCacheClears)
    }

    @Test fun cleanupFailureIsIsolatedAndDoesNotKillCollector() = runTest {
        var failDeleteAll = true
        val flakyDao = object : SightingDao by dao {
            override suspend fun deleteAll() {
                if (failDeleteAll) throw IllegalStateException("disk full")
                dao.deleteAll()
            }
        }
        var imageCacheClears = 0
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(auth, flakyDao, photos, backgroundScope, clearImageCache = { imageCacheClears++ })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        // First sign-out fails on Room, but photo store and image cache still run.
        auth.state.value = SessionState.SignedOut
        assertEquals(1, photos.clearedKeeps.size)
        assertEquals(1, imageCacheClears)

        // Collector is still alive for the next sign-in -> sign-out cycle.
        failDeleteAll = false
        auth.state.value = SessionState.SignedIn(auth.user)
        auth.state.value = SessionState.SignedOut
        assertTrue(dao.rows.value.isEmpty())
        assertEquals(2, photos.clearedKeeps.size)
        assertEquals(2, imageCacheClears)
    }

    @Test fun rapidAccountSwitchWithoutObservingSignedOutStillWipesData() = runTest {
        var imageCacheClears = 0
        val userB = AuthUser(id = "u2", name = "Other", email = "other@example.com", emailVerified = true)
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(auth, dao, photos, backgroundScope, clearImageCache = { imageCacheClears++ })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        // Simulate StateFlow conflation: directly transitioning from user A to user B.
        auth.state.value = SessionState.SignedIn(userB)

        assertTrue(dao.rows.value.isEmpty())
        assertEquals(1, photos.clearedKeeps.size)
        assertEquals(1, imageCacheClears)
    }

    @Test fun rapidSameUserSignOutAndReSignInStillWipesViaSignOutEvent() = runTest {
        var imageCacheClears = 0
        var generation = 1L
        val signOutEvents = MutableSharedFlow<Long>(extraBufferCapacity = 8)
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(
            auth = auth,
            sightings = dao,
            detectPhotos = photos,
            scope = backgroundScope,
            clearImageCache = { imageCacheClears++ },
            signOutEvents = signOutEvents,
            currentSessionGeneration = { generation },
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        // Even if StateFlow conflated SignedOut back to SignedIn(sameUser), the event triggers cleanup.
        generation = 3L
        signOutEvents.tryEmit(2L)

        assertTrue(dao.rows.value.isEmpty())
        assertEquals(1, photos.clearedKeeps.size)
        assertEquals(1, imageCacheClears)
    }

    @Test fun staleSignOutEventArrivingAfterNewUserSignsInDoesNotWipeNewUsersData() = runTest {
        var imageCacheClears = 0
        var generation = 1L
        val signOutEvents = MutableSharedFlow<Long>(extraBufferCapacity = 8)
        val userB = AuthUser(id = "u2", name = "Other", email = "other@example.com", emailVerified = true)
        val userBSighting = row.copy(id = "s2")
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(
            auth = auth,
            sightings = dao,
            detectPhotos = photos,
            scope = backgroundScope,
            clearImageCache = { imageCacheClears++ },
            signOutEvents = signOutEvents,
            currentSessionGeneration = { generation },
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        // User A signs out at generation 2 (StateFlow cleanup runs).
        generation = 2L
        auth.state.value = SessionState.SignedOut
        assertTrue(dao.rows.value.isEmpty())
        assertEquals(1, imageCacheClears)

        // User B signs in at generation 3 and loads fresh sightings.
        generation = 3L
        auth.state.value = SessionState.SignedIn(userB)
        dao.rows.value = listOf(userBSighting)

        // The delayed SignedOutEvent(2) from User A's sign-out arrives after User B signed in.
        signOutEvents.tryEmit(2L)

        // Stale event is ignored: User B's fresh data stays intact.
        assertEquals(listOf(userBSighting), dao.rows.value)
        assertEquals(1, photos.clearedKeeps.size)
        assertEquals(1, imageCacheClears)
    }

    @Test fun staleSignOutEventArrivingAfterConflatedAccountSwitchDoesNotWipeNewUsersData() = runTest {
        var imageCacheClears = 0
        var generation = 1L
        val signOutEvents = MutableSharedFlow<Long>(extraBufferCapacity = 8)
        val userB = AuthUser(id = "u2", name = "Other", email = "other@example.com", emailVerified = true)
        val userBSighting = row.copy(id = "s2")
        auth.state.value = SessionState.SignedIn(auth.user)
        dao.rows.value = listOf(row)
        val cleaner = UserDataCleaner(
            auth = auth,
            sightings = dao,
            detectPhotos = photos,
            scope = backgroundScope,
            clearImageCache = { imageCacheClears++ },
            signOutEvents = signOutEvents,
            currentSessionGeneration = { generation },
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { cleaner.run() }

        // Conflated account switch to User B at generation 3 wipes User A's data once.
        generation = 3L
        auth.state.value = SessionState.SignedIn(userB)
        assertTrue(dao.rows.value.isEmpty())
        assertEquals(1, imageCacheClears)

        // User B loads fresh sightings, then stale SignedOutEvent(2) arrives out of order.
        dao.rows.value = listOf(userBSighting)
        signOutEvents.tryEmit(2L)

        assertEquals(listOf(userBSighting), dao.rows.value)
        assertEquals(1, photos.clearedKeeps.size)
        assertEquals(1, imageCacheClears)
    }
}
