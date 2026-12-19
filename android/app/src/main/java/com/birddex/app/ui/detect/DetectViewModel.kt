package com.birddex.app.ui.detect

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.birds.BirdRepository
import com.birddex.app.data.detect.DetectPhotoStore
import com.birddex.app.data.detect.DetectRepository
import com.birddex.app.data.detect.Detection
import com.birddex.app.data.detect.ImportResult
import com.birddex.app.data.detect.PhotoPreparer
import com.birddex.app.data.detect.PreparedPhoto
import com.birddex.app.data.detect.Usage
import com.birddex.app.data.feedback.FeedbackCategory
import com.birddex.app.data.feedback.FeedbackRepository
import com.birddex.app.data.feedback.FeedbackSent
import com.birddex.app.data.network.ApiError
import com.birddex.app.data.network.ApiResult
import com.birddex.app.data.sightings.SightingRepository
import com.birddex.app.ui.dex.completionPercent
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a photo couldn't be used; shown under the Take / Choose buttons. */
enum class PhotoInputError { NotAnImage, TooLarge, ImportFailed, NoCameraApp, CameraFailed, Unreadable }

data class DetectUiState(
    /** The photo to identify (a private copy), or null before one is chosen. */
    val photo: File? = null,
    /** Copying a picked photo into the cache. */
    val importing: Boolean = false,
    val inputError: PhotoInputError? = null,
    /** Turning [photo] into the JPEGs that get sent; ready when [prepared] is set. */
    val preparing: Boolean = false,
    val prepared: PreparedPhoto? = null,
    /** Waiting for `POST /api/detect`. */
    val detecting: Boolean = false,
    /** The server's answer for [photo]; null until detected. */
    val detection: Detection? = null,
    /** Why the last detect call failed; cleared by retrying. */
    val detectError: ApiError? = null,
    /** The match the user is looking at: the best one at first, or another they tapped. */
    val selectedSlug: String? = null,
    /** Saving the selected match as a sighting (create, then upload the photo). */
    val saving: Boolean = false,
    val saveError: ApiError? = null,
    /** The bird just saved: the "Sighting saved!" screen shows until "Detect another". */
    val saved: Bird? = null,
    /** The open "Report this bird" sheet, or null when it's closed. */
    val report: ReportUiState? = null,
) {
    /** "Detect bird" is shown once the photo is ready and hasn't been identified yet. */
    val canDetect: Boolean get() = prepared != null && !detecting && detection == null

    /** The selected match's bird, with its stats (website: `matchedBird`). */
    val selectedBird: Bird? get() = selectedSlug?.let { detection?.birds?.get(it) }
}

/** "Report this bird": sending, why it failed, or what was sent. */
data class ReportUiState(
    val sending: Boolean = false,
    val error: ApiError? = null,
    val sent: FeedbackSent? = null,
)

/** The user's Dex, for "already recorded" and the progress bar after saving. */
data class DexProgress(val foundBirdIds: Set<Int> = emptySet(), val total: Int = 0) {
    val found: Int get() = foundBirdIds.size
    val percent: Int get() = completionPercent(found, total)
}

/**
 * The Detect tab (website: DetectPage.vue). The photo comes from the system photo picker or
 * the system camera; neither needs a permission. It is prepared (upright, shrunk, JPEG) as
 * soon as it is chosen, like the website, then sent to the model; changing the photo cancels
 * a call that is still running (the website aborts it). The user can then pick another
 * match, save the picked one as a sighting, or report a wrong or missing match to the admins.
 *
 * Both file paths live in [SavedStateHandle], so the chosen photo, and a camera photo that
 * is still being taken, survive the app being killed in the background (camera apps often
 * cause that on phones with little memory). The prepared JPEGs are only kept in memory and
 * are made again from the saved photo after a restart; so is the detection result, which
 * means asking again.
 */
@HiltViewModel
class DetectViewModel internal constructor(
    private val store: DetectPhotoStore,
    private val preparer: PhotoPreparer,
    private val detector: DetectRepository,
    private val sightings: SightingRepository,
    birds: BirdRepository,
    private val feedback: FeedbackRepository,
    private val savedState: SavedStateHandle,
    private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    @Inject
    constructor(
        store: DetectPhotoStore,
        preparer: PhotoPreparer,
        detector: DetectRepository,
        sightings: SightingRepository,
        birds: BirdRepository,
        feedback: FeedbackRepository,
        savedState: SavedStateHandle,
    ) : this(store, preparer, detector, sightings, birds, feedback, savedState, Dispatchers.IO)

    private val _state = MutableStateFlow(DetectUiState())
    val state: StateFlow<DetectUiState> = _state.asStateFlow()

    private val _usage = MutableStateFlow<Usage?>(null)
    val usage = _usage.asStateFlow()
    private var usageJob: Job? = null

    fun refreshUsage() {
        usageJob?.cancel()
        usageJob = viewModelScope.launch {
            _usage.value = (detector.usage() as? ApiResult.Success)?.value
        }
    }

    private val startupCleanupJob: Job
    private var prepareJob: Job? = null
    private var detectJob: Job? = null
    private var reportJob: Job? = null
    private var reportSessionId = 0L
    private var preparingCamera = false

    /** From the saved birds and sightings, so it updates as soon as a save refreshes them. */
    val dex: StateFlow<DexProgress> =
        combine(birds.observeBirds(), sightings.observeSightings()) { allBirds, mine ->
            val ids = allBirds.mapTo(HashSet()) { it.id }
            DexProgress(foundBirdIds = mine.mapTo(HashSet()) { it.birdId }.filterTo(HashSet()) { it in ids }, total = allBirds.size)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DexProgress())

    init {
        startupCleanupJob = viewModelScope.launch {
            val restoredPhoto = savedFile(KEY_PHOTO)
            val pendingCamera = savedFile(KEY_PENDING_CAMERA)
            val keep = buildSet {
                restoredPhoto?.let(::add)
                pendingCamera?.let(::add)
                _state.value.photo?.let(::add)
                savedState.get<String>(KEY_PENDING_CAMERA)?.let(::File)?.let(::add)
            }
            // Drop leftovers from earlier visits, but keep a camera photo that is still on its way.
            store.deleteAllExceptIo(keep)
            if (
                restoredPhoto != null &&
                _state.value.photo == null &&
                !_state.value.importing &&
                _state.value.saved == null &&
                savedState.get<String>(KEY_PHOTO) == restoredPhoto.path
            ) {
                _state.update { it.copy(photo = restoredPhoto) }
                prepare(restoredPhoto)
            }
        }
    }

    /** Before launching the camera: the content:// Uri it should write to, or null on failure. */
    suspend fun prepareCamera(): String? {
        if (_state.value.saving || preparingCamera) return null
        preparingCamera = true
        try {
            startupCleanupJob.join()
            if (_state.value.saving) return null
            _state.update { it.copy(inputError = null) }
            // Delete any abandoned camera target from an earlier attempt that never delivered a result.
            savedState.remove<String>(KEY_PENDING_CAMERA)?.let { priorPath ->
                store.deleteIo(File(priorPath))
            }
            val target = try {
                store.newCameraTargetIo()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            if (target == null) {
                _state.update { it.copy(inputError = PhotoInputError.CameraFailed) }
                return null
            }
            if (_state.value.saving) {
                store.deleteIo(target.file)
                return null
            }
            savedState[KEY_PENDING_CAMERA] = target.file.path
            return target.uri
        } finally {
            preparingCamera = false
        }
    }

    /** The system camera has closed; [saved] is its result (false when the user backed out). */
    fun onCameraResult(saved: Boolean) {
        if (_state.value.saving) return
        val path = savedState.remove<String>(KEY_PENDING_CAMERA) ?: return
        viewModelScope.launch {
            val file = withContext(ioDispatcher) { File(path).takeIf { it.exists() } } ?: return@launch
            if (_state.value.saving) {
                store.deleteIo(file)
                return@launch
            }
            val nonEmpty = saved && withContext(ioDispatcher) { file.length() > 0 }
            if (nonEmpty) {
                usePhoto(file)
            } else {
                store.deleteIo(file)
                // Some camera apps report success without writing anything.
                if (saved) _state.update { it.copy(inputError = PhotoInputError.CameraFailed) }
            }
        }
    }

    /** No app could take the picture. */
    fun onCameraUnavailable() {
        val path = savedState.remove<String>(KEY_PENDING_CAMERA)
        _state.update { it.copy(inputError = PhotoInputError.NoCameraApp) }
        if (path != null) {
            viewModelScope.launch { store.deleteIo(File(path)) }
        }
    }

    /** The photo picker has closed; [uri] is null when the user backed out. */
    fun onPhotoPicked(uri: String?) {
        if (uri == null || _state.value.importing || _state.value.saving) return
        _state.update { it.copy(importing = true, inputError = null) }
        viewModelScope.launch {
            startupCleanupJob.join()
            if (_state.value.saving) {
                _state.update { it.copy(importing = false) }
                return@launch
            }
            val result = store.importPicked(uri)
            _state.update { it.copy(importing = false) }
            if (_state.value.saving) {
                if (result is ImportResult.Success) store.deleteIo(result.file)
                return@launch
            }
            val error = when (result) {
                is ImportResult.Success -> {
                    usePhoto(result.file)
                    null
                }
                ImportResult.NotAnImage -> PhotoInputError.NotAnImage
                ImportResult.TooLarge -> PhotoInputError.TooLarge
                ImportResult.Failed -> PhotoInputError.ImportFailed
            }
            if (error != null) _state.update { it.copy(inputError = error) }
        }
    }

    /** "Detect bird", and "Retry" after a failure. */
    fun detect() {
        val current = _state.value
        val jpeg = current.prepared?.detectJpeg ?: return
        if (current.detecting) return
        _state.update { it.copy(detecting = true, detection = null, detectError = null, selectedSlug = null) }
        detectJob = viewModelScope.launch {
            val result = detector.detect(jpeg)
            refreshUsage()
            _state.update {
                when (result) {
                    is ApiResult.Success -> it.copy(
                        detecting = false,
                        detection = result.value,
                        selectedSlug = result.value.bestMatch?.slug,
                    )
                    is ApiResult.Failure -> it.copy(detecting = false, detectError = result.error)
                }
            }
        }
    }

    /**
     * "Not this bird? Tap another match." Only matches the server sent a bird for can be picked:
     * it looks them all up in the same table the Dex comes from, so a label without a row is a
     * species the app knows nothing about (website: falls back to the Dex, which lacks it too).
     */
    fun selectMatch(label: String) {
        if (_state.value.saving) return // the save is for the bird shown when it started
        if (_state.value.detection?.birds?.containsKey(label) != true) return
        _state.update { it.copy(selectedSlug = label) }
    }

    /**
     * "Save to MyDex": records the selected match with the 2048 px photo. On success the
     * photo is no longer needed, so it is deleted and the "Sighting saved!" screen shows.
     */
    fun save(notes: String, shareToGallery: Boolean) {
        val current = _state.value
        val bird = current.selectedBird ?: return
        val jpeg = current.prepared?.uploadJpeg ?: return
        if (current.saving) return
        _state.update { it.copy(saving = true, saveError = null) }
        viewModelScope.launch {
            when (val result = sightings.create(bird.id, notes.trim().ifEmpty { null }, shareToGallery, jpeg)) {
                is ApiResult.Success -> {
                    current.photo?.let { store.deleteIo(it) }
                    savedState.remove<String>(KEY_PHOTO)
                    reportSessionId++
                    _state.value = DetectUiState(saved = bird)
                }
                is ApiResult.Failure -> _state.update { it.copy(saving = false, saveError = result.error) }
            }
            refreshUsage()
        }
    }

    /** "Wrong match? Report this bird", under the results. */
    fun openReport() {
        if (_state.value.detection == null) return
        reportSessionId++
        _state.update { it.copy(report = ReportUiState()) }
    }

    /** Cancel, swiping the sheet away, or two seconds after it was sent. A send keeps going. */
    fun closeReport() {
        reportSessionId++
        _state.update { it.copy(report = null) }
    }

    /**
     * Sends the report with the details on screen (website: ReportMatchModal.vue), the note,
     * and the 2048 px photo, marked as coming from the app.
     */
    fun sendReport(note: String) {
        val current = _state.value
        val report = current.report ?: return
        val detection = current.detection ?: return
        if (report.sending || report.sent != null || reportJob?.isActive == true) return
        val session = reportSessionId
        val message = detectionReportMessage(detectionReportDetails(current.selectedBird, detection.predictions), note)
        _state.update { it.copy(report = ReportUiState(sending = true)) }
        reportJob = viewModelScope.launch {
            val result = feedback.send(
                FeedbackCategory.Detection,
                message,
                FeedbackRepository.appPage("/detect"),
                current.prepared?.uploadJpeg,
            )
            refreshUsage()
            if (session != reportSessionId) return@launch
            _state.update { state ->
                val open = state.report ?: return@update state // closed meanwhile
                state.copy(
                    report = when (result) {
                        is ApiResult.Success -> open.copy(sending = false, sent = result.value)
                        is ApiResult.Failure -> open.copy(sending = false, error = result.error)
                    },
                )
            }
        }
    }

    /** "Detect another", from the "Sighting saved!" screen. */
    fun detectAnother() {
        reportSessionId++
        _state.update { DetectUiState(importing = it.importing) }
    }

    /** "Change photo": back to the Take / Choose buttons, abandoning any detection. */
    fun clearPhoto() {
        if (_state.value.saving) return // half a save would leave a sighting without its photo
        prepareJob?.cancel()
        detectJob?.cancel()
        reportSessionId++
        val oldPhoto = _state.value.photo
        savedState.remove<String>(KEY_PHOTO)
        _state.update { DetectUiState(importing = it.importing) }
        if (oldPhoto != null) {
            viewModelScope.launch { store.deleteIo(oldPhoto) }
        }
    }

    private fun usePhoto(file: File) {
        detectJob?.cancel() // its answer would be for the old photo
        reportSessionId++
        val oldPhoto = _state.value.photo?.takeIf { it != file }
        savedState[KEY_PHOTO] = file.path
        _state.update {
            it.copy(
                photo = file,
                inputError = null,
                detecting = false,
                detection = null,
                detectError = null,
                selectedSlug = null,
                saveError = null,
                saved = null,
                report = null,
            )
        }
        if (oldPhoto != null) {
            viewModelScope.launch { store.deleteIo(oldPhoto) }
        }
        prepare(file)
    }

    /** Website: resizeImage at 1280 px (detect) and 2048 px (upload), both started on selection. */
    private fun prepare(file: File) {
        prepareJob?.cancel()
        _state.update { it.copy(preparing = true, prepared = null) }
        prepareJob = viewModelScope.launch {
            val prepared = preparer.prepare(file)
            if (_state.value.photo != file) return@launch // replaced or cleared meanwhile
            if (prepared != null) {
                _state.update { it.copy(preparing = false, prepared = prepared) }
            } else {
                // Not a photo this phone can decode (website: "Failed to process image").
                store.deleteIo(file)
                savedState.remove<String>(KEY_PHOTO)
                _state.update {
                    it.copy(photo = null, preparing = false, inputError = PhotoInputError.Unreadable)
                }
            }
        }
    }

    /** A saved path, if its file still exists (the system may clear the cache at any time). */
    private suspend fun savedFile(key: String): File? {
        val path = savedState.get<String>(key) ?: return null
        return withContext(ioDispatcher) { File(path).takeIf { it.exists() } }
    }

    private companion object {
        const val KEY_PHOTO = "detect_photo"
        const val KEY_PENDING_CAMERA = "detect_pending_camera"
    }
}
