package com.birddex.app.ui.detect

import androidx.lifecycle.SavedStateHandle
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.birds.BirdRepository
import com.birddex.app.data.detect.CacheDetectPhotoStore
import com.birddex.app.data.detect.CameraTarget
import com.birddex.app.data.detect.DetectPhotoStore
import com.birddex.app.data.detect.DetectRepository
import com.birddex.app.data.detect.Detection
import com.birddex.app.data.detect.Prediction
import com.birddex.app.data.detect.ImportResult
import com.birddex.app.data.detect.PhotoPreparer
import com.birddex.app.data.detect.PreparedPhoto
import com.birddex.app.data.feedback.FeedbackCategory
import com.birddex.app.data.feedback.FeedbackRepository
import com.birddex.app.data.feedback.FeedbackSent
import com.birddex.app.data.network.ApiError
import com.birddex.app.data.network.ApiResult
import com.birddex.app.data.sightings.Sighting
import com.birddex.app.data.sightings.SightingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DetectViewModelTest {

    @get:Rule val temp = TemporaryFolder()

    /** Real files in a temp folder; only the Uri handling is faked. */
    private inner class FakeDetectPhotoStore : DetectPhotoStore {
        val dir: File by lazy { temp.newFolder("detect") }
        private var counter = 0
        var importResult: (() -> ImportResult)? = null
        var importGate: CompletableDeferred<Unit>? = null
        var cleanupGate: CompletableDeferred<Unit>? = null
        val imported = mutableListOf<String>()

        override fun newCameraTarget(): CameraTarget {
            val file = dir.resolve("camera-${counter++}.jpg").apply { createNewFile() }
            return CameraTarget(file, "content://photos/${file.name}")
        }

        override suspend fun newCameraTargetIo(): CameraTarget = newCameraTarget()

        override suspend fun importPicked(uri: String): ImportResult {
            imported += uri
            importGate?.await()
            return importResult?.invoke()
                ?: ImportResult.Success(dir.resolve("picked-${counter++}.jpg").apply { writeText("photo") })
        }

        override fun delete(file: File) {
            file.delete()
        }

        override suspend fun deleteIo(file: File) = delete(file)

        override fun deleteAllExcept(keep: Set<File>) = CacheDetectPhotoStore.deleteAllExcept(dir, keep)

        override suspend fun deleteAllExceptIo(keep: Set<File>) {
            cleanupGate?.await()
            deleteAllExcept(keep)
        }
    }

    /** "Prepares" a photo into its own file name, so tests can tell which photo a result is for. */
    private class FakePhotoPreparer : PhotoPreparer {
        val prepared = mutableListOf<String>()
        var unreadable = false
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun prepare(photo: File): PreparedPhoto? {
            prepared += photo.name
            gate?.await()
            return if (unreadable) null else PreparedPhoto(photo.name.toByteArray(), "${photo.name}-upload".toByteArray())
        }
    }

    private class FakeDetectRepository : DetectRepository {
        override suspend fun usage() = ApiResult.Failure(ApiError.Network)
        /** What each call sent, as text (the fake preparer's "JPEG" is the photo's file name). */
        val sent = mutableListOf<String>()
        var result: ApiResult<Detection> = ApiResult.Success(sparrow)
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = 0
        override suspend fun detect(jpeg: ByteArray): ApiResult<Detection> {
            sent += jpeg.decodeToString()
            try {
                gate?.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
            return result
        }
    }

    private class FakeSightingRepository : SightingRepository {
        data class Created(val birdId: Int, val notes: String?, val isPublic: Boolean, val photo: String)
        val saved = MutableStateFlow<List<Sighting>>(emptyList())
        val created = mutableListOf<Created>()
        var result: ApiResult<Unit> = ApiResult.Success(Unit)
        var gate: CompletableDeferred<Unit>? = null
        override fun observeSightings() = saved
        override suspend fun refresh() = ApiResult.Success(Unit)
        override suspend fun setPublic(id: String, isPublic: Boolean) = ApiResult.Success(Unit)
        override suspend fun delete(id: String) = ApiResult.Success(Unit)
        override suspend fun create(birdId: Int, notes: String?, isPublic: Boolean, photoJpeg: ByteArray): ApiResult<Unit> {
            created += Created(birdId, notes, isPublic, photoJpeg.decodeToString())
            gate?.await()
            return result
        }
        override suspend fun deleteAll() = ApiResult.Success(0)
    }

    private class FakeBirdRepository : BirdRepository {
        val saved = MutableStateFlow<List<Bird>>(emptyList())
        override fun observeBirds() = saved
        override suspend fun refresh() = ApiResult.Success(Unit)
    }

    private class FakeFeedbackRepository : FeedbackRepository {
        data class Sent(val category: FeedbackCategory, val message: String, val page: String, val photo: String?)
        val sent = mutableListOf<Sent>()
        var result: ApiResult<FeedbackSent> = ApiResult.Success(FeedbackSent(photoUploaded = true))
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun send(category: FeedbackCategory, message: String, page: String, photoJpeg: ByteArray?): ApiResult<FeedbackSent> {
            sent += Sent(category, message, page, photoJpeg?.decodeToString())
            gate?.await()
            return result
        }
    }

    private val store = FakeDetectPhotoStore()
    private val preparer = FakePhotoPreparer()
    private val detector = FakeDetectRepository()
    private val sightings = FakeSightingRepository()
    private val birds = FakeBirdRepository()
    private val feedback = FakeFeedbackRepository()
    private val savedState = SavedStateHandle()

    private lateinit var testDispatcher: TestDispatcher

    @Before fun setUp() {
        testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun open() = DetectViewModel(store, preparer, detector, sightings, birds, feedback, savedState, testDispatcher)

    /** Which photo the prepared JPEGs were made from (see FakePhotoPreparer). */
    private fun DetectViewModel.preparedFrom(): String? = state.value.prepared?.detectJpeg?.decodeToString()

    /** What the camera app does: writes the photo into the file behind the Uri. */
    private fun cameraWrites(uri: String) = store.dir.resolve(uri.substringAfterLast('/')).writeText("jpeg")

    // --- camera ---

    @Test fun takenPhotoIsUsed() = runTest {
        val vm = open()
        val uri = vm.prepareCamera()!!
        assertEquals("content://photos/camera-0.jpg", uri)

        cameraWrites(uri)
        vm.onCameraResult(saved = true)

        assertEquals("camera-0.jpg", vm.state.value.photo?.name)
        assertNull(vm.state.value.inputError)
    }

    @Test fun backingOutOfTheCameraLeavesNoFile() = runTest {
        val vm = open()
        vm.prepareCamera()

        vm.onCameraResult(saved = false)

        assertNull(vm.state.value.photo)
        assertNull(vm.state.value.inputError) // backing out isn't an error
        assertTrue(store.dir.list()!!.isEmpty())
    }

    @Test fun cameraThatSavesNothingIsReported() = runTest {
        val vm = open()
        vm.prepareCamera()

        vm.onCameraResult(saved = true) // "OK", but the file is still empty

        assertNull(vm.state.value.photo)
        assertEquals(PhotoInputError.CameraFailed, vm.state.value.inputError)
        assertTrue(store.dir.list()!!.isEmpty())
    }

    @Test fun photoTakenWhileTheAppWasKilledIsStillUsed() = runTest {
        val uri = open().prepareCamera()!!
        cameraWrites(uri)

        // The app was killed while the camera was open; it comes back with only its saved state.
        val restored = open()
        assertTrue(store.dir.resolve("camera-0.jpg").exists()) // not cleaned up as a leftover
        restored.onCameraResult(saved = true)

        assertEquals("camera-0.jpg", restored.state.value.photo?.name)
    }

    @Test fun noCameraAppIsReported() = runTest {
        val vm = open()
        vm.prepareCamera()

        vm.onCameraUnavailable()

        assertEquals(PhotoInputError.NoCameraApp, vm.state.value.inputError)
        assertTrue(store.dir.list()!!.isEmpty())
        vm.onCameraResult(saved = true) // a stray result afterwards does nothing
        assertNull(vm.state.value.photo)
    }

    @Test fun prepareCameraDeletesAbandonedPendingFile() = runTest {
        val vm = open()
        val first = vm.prepareCamera()!!
        assertTrue(store.dir.resolve(first.substringAfterLast('/')).exists())

        val second = vm.prepareCamera()!!
        assertFalse(store.dir.resolve(first.substringAfterLast('/')).exists())
        assertEquals(listOf(second.substringAfterLast('/')), store.dir.list()!!.toList())
    }

    // --- photo picker ---

    @Test fun pickedPhotoIsCopiedAndUsed() {
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/42")

        assertEquals(listOf("content://media/picker/0/42"), store.imported)
        assertEquals("picked-0.jpg", vm.state.value.photo?.name)
        assertFalse(vm.state.value.importing)
    }

    @Test fun backingOutOfThePickerChangesNothing() {
        val vm = open()
        vm.onPhotoPicked(null)

        assertTrue(store.imported.isEmpty())
        assertEquals(DetectUiState(), vm.state.value)
        assertTrue(preparer.prepared.isEmpty())
    }

    @Test fun importErrorsAreReported() {
        val vm = open()
        val cases = mapOf(
            ImportResult.NotAnImage to PhotoInputError.NotAnImage,
            ImportResult.TooLarge to PhotoInputError.TooLarge,
            ImportResult.Failed to PhotoInputError.ImportFailed,
        )
        for ((result, error) in cases) {
            store.importResult = { result }
            vm.onPhotoPicked("content://media/picker/0/1")
            assertEquals(error, vm.state.value.inputError)
            assertNull(vm.state.value.photo)
        }
    }

    @Test fun showsProgressWhileCopyingAndIgnoresASecondPick() = runTest {
        val gate = CompletableDeferred<Unit>()
        store.importGate = gate
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/1")
        assertTrue(vm.state.value.importing)
        vm.onPhotoPicked("content://media/picker/0/2")

        gate.complete(Unit)
        assertEquals(1, store.imported.size)
        assertFalse(vm.state.value.importing)
    }

    @Test fun aNewErrorClearsWhenThePhotoWorks() {
        val vm = open()
        store.importResult = { ImportResult.Failed }
        vm.onPhotoPicked("content://media/picker/0/1")

        store.importResult = null
        vm.onPhotoPicked("content://media/picker/0/2")

        assertNull(vm.state.value.inputError)
        assertEquals("picked-0.jpg", vm.state.value.photo?.name)
    }

    // --- replacing, clearing, restoring ---

    @Test fun newPhotoReplacesAndDeletesTheOldOne() = runTest {
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")
        val first = vm.state.value.photo!!

        val uri = vm.prepareCamera()!!
        cameraWrites(uri)
        vm.onCameraResult(saved = true)

        assertFalse(first.exists())
        assertEquals(listOf("camera-1.jpg"), store.dir.list()!!.toList())
    }

    @Test fun changePhotoDeletesItAndGoesBackToTheButtons() {
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")
        val photo = vm.state.value.photo!!

        vm.clearPhoto()

        assertNull(vm.state.value.photo)
        assertFalse(photo.exists())
        assertNull(open().state.value.photo) // stays cleared after the app restarts
    }

    @Test fun photoSurvivesTheAppBeingKilled() {
        open().onPhotoPicked("content://media/picker/0/1")

        assertEquals("picked-0.jpg", open().state.value.photo?.name)
    }

    @Test fun photoClearedFromTheCacheIsForgotten() {
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")
        vm.state.value.photo!!.delete() // the system cleared the cache

        assertNull(open().state.value.photo)
    }

    @Test fun leftoversFromEarlierVisitsAreDeleted() {
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")
        store.dir.resolve("camera-old.jpg").writeText("old")
        store.dir.resolve("picked-old.jpg").writeText("old")

        open()

        assertEquals(listOf("picked-0.jpg"), store.dir.list()!!.toList())
    }

    @Test fun pickingDuringStartupCleanupDoesNotLoseFreshPhoto() = runTest {
        store.dir.resolve("stale.jpg").writeText("old")
        val gate = CompletableDeferred<Unit>()
        store.cleanupGate = gate
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/1")
        assertTrue(vm.state.value.importing)
        assertTrue(store.imported.isEmpty()) // waits for startup cleanup first

        gate.complete(Unit)
        assertFalse(vm.state.value.importing)
        assertEquals("picked-0.jpg", vm.state.value.photo?.name)
        assertEquals(listOf("picked-0.jpg"), store.dir.list()!!.toList())
    }

    // --- preparing the photo ---

    @Test fun chosenPhotoIsPreparedStraightAway() = runTest {
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")

        assertEquals(listOf("picked-0.jpg"), preparer.prepared)
        assertEquals("picked-0.jpg", vm.preparedFrom())
        assertFalse(vm.state.value.preparing)

        val uri = vm.prepareCamera()!!
        cameraWrites(uri)
        vm.onCameraResult(saved = true)
        assertEquals("camera-1.jpg", vm.preparedFrom())
    }

    @Test fun showsPreparingUntilDone() {
        val gate = CompletableDeferred<Unit>()
        preparer.gate = gate
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/1")
        assertTrue(vm.state.value.preparing)
        assertNull(vm.state.value.prepared)

        gate.complete(Unit)
        assertFalse(vm.state.value.preparing)
        assertEquals("picked-0.jpg", vm.preparedFrom())
    }

    @Test fun restoredPhotoIsPreparedAgain() {
        open().onPhotoPicked("content://media/picker/0/1")
        preparer.prepared.clear()

        val restored = open() // the app was killed; the JPEGs were only in memory

        assertEquals(listOf("picked-0.jpg"), preparer.prepared)
        assertEquals("picked-0.jpg", restored.preparedFrom())
    }

    @Test fun unreadablePhotoIsDroppedAndReported() {
        preparer.unreadable = true
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/1")

        with(vm.state.value) {
            assertNull(photo)
            assertFalse(preparing)
            assertEquals(PhotoInputError.Unreadable, inputError)
        }
        assertTrue(store.dir.list()!!.isEmpty())
        assertNull(open().state.value.photo) // not restored after a restart either
    }

    @Test fun unreadablePhotoErrorSurvivesAsyncImportCompletion() = runTest {
        val gate = CompletableDeferred<Unit>()
        store.importGate = gate
        preparer.unreadable = true
        val vm = open()

        vm.onPhotoPicked("content://media/picker/0/1")
        assertTrue(vm.state.value.importing)

        gate.complete(Unit)
        with(vm.state.value) {
            assertFalse(importing)
            assertNull(photo)
            assertEquals(PhotoInputError.Unreadable, inputError)
        }
    }

    @Test fun replacedPhotoNeverShowsTheOldResult() = runTest {
        val gate = CompletableDeferred<Unit>()
        preparer.gate = gate
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")

        val uri = vm.prepareCamera()!!
        cameraWrites(uri)
        vm.onCameraResult(saved = true) // a new photo while the first is still being prepared
        gate.complete(Unit)

        assertEquals(listOf("picked-0.jpg", "camera-1.jpg"), preparer.prepared)
        assertEquals("camera-1.jpg", vm.preparedFrom())
    }

    @Test fun changePhotoStopsPreparing() {
        val gate = CompletableDeferred<Unit>()
        preparer.gate = gate
        val vm = open()
        vm.onPhotoPicked("content://media/picker/0/1")

        vm.clearPhoto()
        gate.complete(Unit)

        assertEquals(DetectUiState(), vm.state.value)
    }

    // --- detecting ---

    private fun withPhoto(): DetectViewModel = open().apply { onPhotoPicked("content://media/picker/0/1") }

    @Test fun detectSendsTheDetectionJpegAndShowsTheAnswer() {
        val vm = withPhoto()
        assertTrue(vm.state.value.canDetect)

        vm.detect()

        assertEquals(listOf("picked-0.jpg"), detector.sent) // detectJpeg, not the upload one
        with(vm.state.value) {
            assertFalse(detecting)
            assertEquals(sparrow, detection)
            assertNull(detectError)
            assertFalse(canDetect) // the button gives way to the results
        }
    }

    @Test fun cannotDetectUntilThePhotoIsPrepared() {
        preparer.gate = CompletableDeferred()
        val vm = withPhoto()
        assertFalse(vm.state.value.canDetect)

        vm.detect()

        assertTrue(detector.sent.isEmpty())
    }

    @Test fun showsDetectingAndIgnoresASecondTap() {
        detector.gate = CompletableDeferred()
        val vm = withPhoto()

        vm.detect()
        assertTrue(vm.state.value.detecting)
        assertFalse(vm.state.value.canDetect)
        vm.detect()

        detector.gate!!.complete(Unit)
        assertEquals(1, detector.sent.size)
        assertFalse(vm.state.value.detecting)
    }

    @Test fun failureIsShownAndRetryWorks() {
        detector.result = ApiResult.Failure(ApiError.Network)
        val vm = withPhoto()

        vm.detect()
        assertEquals(ApiError.Network, vm.state.value.detectError)
        assertNull(vm.state.value.detection)

        detector.result = ApiResult.Success(sparrow)
        vm.detect() // "Retry"
        assertNull(vm.state.value.detectError)
        assertEquals(sparrow, vm.state.value.detection)
        assertEquals(2, detector.sent.size)
    }

    @Test fun noBirdDetectedIsAResultNotAnError() {
        detector.result = ApiResult.Success(Detection())
        val vm = withPhoto()

        vm.detect()

        assertEquals(Detection(), vm.state.value.detection)
        assertNull(vm.state.value.detectError)
    }

    @Test fun changePhotoCancelsTheCall() {
        detector.gate = CompletableDeferred()
        val vm = withPhoto()
        vm.detect()

        vm.clearPhoto()

        assertEquals(1, detector.cancelled)
        assertEquals(DetectUiState(), vm.state.value)
    }

    @Test fun newPhotoCancelsTheCallAndStartsFresh() = runTest {
        detector.gate = CompletableDeferred()
        val vm = withPhoto()
        vm.detect()

        val uri = vm.prepareCamera()!!
        cameraWrites(uri)
        vm.onCameraResult(saved = true)

        assertEquals(1, detector.cancelled)
        with(vm.state.value) {
            assertFalse(detecting)
            assertNull(detection)
            assertTrue(canDetect) // ready to detect the new photo
        }
    }

    @Test fun newPhotoClearsTheOldAnswer() {
        val vm = withPhoto()
        vm.detect()
        assertEquals(sparrow, vm.state.value.detection)

        vm.onPhotoPicked("content://media/picker/0/2")

        assertNull(vm.state.value.detection)
        assertTrue(vm.state.value.canDetect)
    }

    // --- picking a match ---

    @Test fun bestMatchIsShownFirst() {
        detector.result = ApiResult.Success(threeMatches)
        val vm = withPhoto()

        vm.detect()

        assertEquals("house_sparrow", vm.state.value.selectedSlug)
        assertEquals(houseSparrow, vm.state.value.selectedBird)
    }

    @Test fun tappingAnotherMatchShowsThatBird() {
        detector.result = ApiResult.Success(threeMatches)
        val vm = withPhoto()
        vm.detect()

        vm.selectMatch("spotted_turtle_dove")

        assertEquals(dove, vm.state.value.selectedBird)
        assertEquals(1, detector.sent.size) // no new request: the stats came with the answer
    }

    @Test fun matchWithoutABirdRowCantBePicked() {
        detector.result = ApiResult.Success(threeMatches)
        val vm = withPhoto()
        vm.detect()

        vm.selectMatch("removed_bird")
        vm.selectMatch("not_even_a_match")

        assertEquals(houseSparrow, vm.state.value.selectedBird)
    }

    @Test fun nothingIsPickedBeforeDetecting() {
        val vm = withPhoto()

        vm.selectMatch("house_sparrow")

        assertNull(vm.state.value.selectedSlug)
    }

    @Test fun topMatchWithoutABirdRowLeavesNothingPicked() {
        // The server's "bird" is null when its top label has no row (website: no stats card).
        detector.result = ApiResult.Success(threeMatches.copy(predictions = threeMatches.predictions.reversed(), bestMatch = null))
        val vm = withPhoto()

        vm.detect()

        assertNull(vm.state.value.selectedBird)
        vm.selectMatch("house_sparrow")
        assertEquals(houseSparrow, vm.state.value.selectedBird)
    }

    @Test fun newPhotoOrNewDetectionClearsThePick() {
        detector.result = ApiResult.Success(threeMatches)
        val vm = withPhoto()
        vm.detect()
        vm.selectMatch("spotted_turtle_dove")

        detector.gate = CompletableDeferred()
        vm.onPhotoPicked("content://media/picker/0/2")
        assertNull(vm.state.value.selectedSlug)
        vm.detect()
        assertNull(vm.state.value.selectedSlug) // not while the new answer is on its way

        detector.gate!!.complete(Unit)
        assertEquals("house_sparrow", vm.state.value.selectedSlug)
    }

    // --- saving ---

    /** A photo detected as threeMatches, with the house sparrow picked. */
    private fun detected(): DetectViewModel {
        detector.result = ApiResult.Success(threeMatches)
        return withPhoto().apply { detect() }
    }

    @Test fun saveSendsThePickedBirdTheBigPhotoAndTheForm() {
        val vm = detected()
        vm.selectMatch("spotted_turtle_dove")

        vm.save("  Two of them on the fence \n", shareToGallery = true)

        // The 2048 px upload JPEG (the fake preparer names it "<file>-upload"), notes trimmed.
        assertEquals(
            listOf(FakeSightingRepository.Created(31, "Two of them on the fence", true, "picked-0.jpg-upload")),
            sightings.created,
        )
    }

    @Test fun blankNotesAreSentAsNone() {
        val vm = detected()

        vm.save("   ", shareToGallery = false)

        assertNull(sightings.created.single().notes)
    }

    @Test fun savedShowsTheBirdAndLetsGoOfThePhoto() {
        val vm = detected()
        val photo = vm.state.value.photo!!

        vm.save("", shareToGallery = false)

        assertEquals(DetectUiState(saved = houseSparrow), vm.state.value)
        assertFalse(photo.exists())
        assertEquals(DetectUiState(), open().state.value) // after a restart: back to the start
    }

    @Test fun detectAnotherStartsOver() {
        val vm = detected()
        vm.save("", shareToGallery = false)

        vm.detectAnother()

        assertEquals(DetectUiState(), vm.state.value)
    }

    @Test fun failedSaveKeepsEverythingForARetry() {
        sightings.result = ApiResult.Failure(ApiError.Network)
        val vm = detected()

        vm.save("notes", shareToGallery = false)

        with(vm.state.value) {
            assertFalse(saving)
            assertEquals(ApiError.Network, saveError)
            assertEquals(houseSparrow, selectedBird)
            assertTrue(photo!!.exists())
        }

        sightings.result = ApiResult.Success(Unit)
        vm.save("notes", shareToGallery = false)
        assertEquals(houseSparrow, vm.state.value.saved)
        assertEquals(2, sightings.created.size)
    }

    @Test fun whileSavingNothingElseCanChange() = runTest {
        val vm = detected()
        sightings.gate = CompletableDeferred()

        vm.save("", shareToGallery = false)
        assertTrue(vm.state.value.saving)
        vm.save("", shareToGallery = false) // double tap
        vm.selectMatch("spotted_turtle_dove")
        vm.clearPhoto()
        assertNull(vm.prepareCamera())
        vm.onCameraResult(saved = true)
        vm.onPhotoPicked("content://media/picker/0/99")

        with(vm.state.value) {
            assertEquals(houseSparrow, selectedBird)
            assertTrue(photo!!.exists())
        }
        assertEquals(1, store.imported.size) // second pick was ignored
        sightings.gate!!.complete(Unit)
        assertEquals(1, sightings.created.size)
        assertEquals(houseSparrow, vm.state.value.saved)
    }

    @Test fun cannotSaveWithoutAPickedBird() {
        detector.result = ApiResult.Success(Detection()) // nothing detected
        val vm = withPhoto().apply { detect() }

        vm.save("", shareToGallery = false)

        assertTrue(sightings.created.isEmpty())
    }

    @Test fun dexProgressCountsSpeciesFound() = runTest {
        birds.saved.value = listOf(houseSparrow, dove)
        val vm = open()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.dex.collect {} }
        assertEquals(DexProgress(emptySet(), 2), vm.dex.value)

        // Two sparrows count once; a sighting of a bird no longer in the list doesn't count.
        sightings.saved.value = listOf(sightingOf("a", 14), sightingOf("b", 14), sightingOf("c", 99))

        with(vm.dex.value) {
            assertEquals(setOf(14), foundBirdIds)
            assertEquals(1, found)
            assertEquals(50, percent)
        }
    }

    // --- reporting a wrong match ---

    @Test fun reportSendsTheDetailsOnScreenTheNoteAndTheBigPhoto() {
        val vm = detected()
        vm.selectMatch("spotted_turtle_dove")
        vm.openReport()

        vm.sendReport("It's a Noisy Miner")

        val sent = feedback.sent.single()
        assertEquals(FeedbackCategory.Detection, sent.category)
        assertEquals("android:/detect", sent.page)
        assertEquals("picked-0.jpg-upload", sent.photo)
        assertEquals(
            detectionReportMessage(detectionReportDetails(dove, threeMatches.predictions), "It's a Noisy Miner"),
            sent.message,
        )
        assertTrue(sent.message.contains("Best match shown: Spotted Turtle-dove (spotted_turtle_dove)"))
        assertEquals(ReportUiState(sent = FeedbackSent(photoUploaded = true)), vm.state.value.report)
    }

    @Test fun reportNeedsADetection() {
        val vm = withPhoto()
        vm.openReport()
        assertNull(vm.state.value.report)
    }

    @Test fun nothingDetectedCanStillBeReported() {
        detector.result = ApiResult.Success(Detection())
        val vm = withPhoto().apply { detect() }
        vm.openReport()

        vm.sendReport("")

        assertEquals("Wrong / missing match reported from the detect screen.\n\n", feedback.sent.single().message)
    }

    @Test fun failedReportShowsTheErrorAndCanBeSentAgain() {
        feedback.result = ApiResult.Failure(ApiError.Network)
        val vm = detected()
        vm.openReport()

        vm.sendReport("")
        assertEquals(ReportUiState(error = ApiError.Network), vm.state.value.report)

        feedback.result = ApiResult.Success(FeedbackSent(photoUploaded = false))
        vm.sendReport("")
        assertEquals(ReportUiState(sent = FeedbackSent(photoUploaded = false)), vm.state.value.report)
        assertEquals(2, feedback.sent.size)
    }

    @Test fun sendingTwiceSendsOnce() {
        feedback.gate = CompletableDeferred()
        val vm = detected()
        vm.openReport()

        vm.sendReport("")
        assertEquals(ReportUiState(sending = true), vm.state.value.report)
        vm.sendReport("")
        feedback.gate!!.complete(Unit)
        vm.sendReport("") // already sent

        assertEquals(1, feedback.sent.size)
    }

    @Test fun closingWhileSendingLetsItFinishQuietly() {
        feedback.gate = CompletableDeferred()
        val vm = detected()
        vm.openReport()
        vm.sendReport("")

        vm.closeReport()
        feedback.gate!!.complete(Unit)

        assertEquals(1, feedback.sent.size)
        assertNull(vm.state.value.report) // doesn't pop open again
    }

    @Test fun closingAndReopeningReportWhileSendingBlocksDuplicatesAndDoesNotClobber() {
        feedback.gate = CompletableDeferred()
        val vm = detected()
        vm.openReport()
        vm.sendReport("first")

        vm.closeReport()
        vm.openReport()
        vm.sendReport("duplicate") // active send blocks duplicate submission

        assertEquals(1, feedback.sent.size)
        assertEquals(ReportUiState(), vm.state.value.report)

        feedback.gate!!.complete(Unit)
        // Completion from the closed session must not clobber the reopened sheet.
        assertEquals(ReportUiState(), vm.state.value.report)
    }

    @Test fun newPhotoClosesTheReport() {
        val vm = detected()
        vm.openReport()

        vm.onPhotoPicked("content://media/picker/0/2")

        assertNull(vm.state.value.report)
    }

    private fun sightingOf(id: String, birdId: Int) =
        Sighting(id = id, birdId = birdId, slug = "x", birdName = "x", createdAt = "2026-11-20T00:00:00Z")

    private companion object {
        val sparrow = Detection(predictions = listOf(Prediction("house_sparrow", 91.37)))

        val houseSparrow = Bird(id = 14, name = "House Sparrow", scientificName = "Passer domesticus", slug = "house_sparrow")
        val dove = Bird(id = 31, name = "Spotted Turtle-dove", scientificName = "Spilopelia chinensis", slug = "spotted_turtle_dove")
        val threeMatches = Detection(
            predictions = listOf(
                Prediction("house_sparrow", 91.37),
                Prediction("spotted_turtle_dove", 4.2),
                Prediction("removed_bird", 0.5),
            ),
            bestMatch = houseSparrow,
            birds = mapOf("house_sparrow" to houseSparrow, "spotted_turtle_dove" to dove),
        )
    }
}
