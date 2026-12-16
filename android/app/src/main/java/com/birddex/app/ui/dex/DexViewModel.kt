package com.birddex.app.ui.dex

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.birddex.app.data.auth.AuthRepository
import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.birds.BirdRepository
import com.birddex.app.data.network.ApiError
import com.birddex.app.data.network.ApiResult
import com.birddex.app.data.sightings.Sighting
import com.birddex.app.data.sightings.SightingRepository
import com.birddex.app.ui.components.PhotoSaver
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

@Immutable
data class DexUiState(
    val entries: List<DexEntry> = emptyList(),
    val filter: DexFilter = DexFilter.All,
    /** For "Welcome back, …"; null until the session is confirmed (e.g. offline launch). */
    val userName: String? = null,
    /** False until the saved copy has been read once (a few milliseconds at most). */
    val cacheLoaded: Boolean = false,
    val refreshing: Boolean = false,
    /** Last refresh failure; with saved birds on screen it just means "showing saved copy". */
    val refreshError: ApiError? = null,
    /** Sightings with a share/save/delete request in flight (their buttons are disabled). */
    val busySightingIds: Set<String> = emptySet(),
    val foundCount: Int = entries.count { it.found },
    val percent: Int = completionPercent(foundCount, entries.size),
    val visibleEntries: List<DexEntry> = entries.filteredBy(filter),
) {
    val totalCount: Int get() = entries.size
}

/** One-off feedback shown as a short message. */
enum class DexMessage { ShareFailed, Deleted, DeleteFailed, PhotoSaved, PhotoSaveFailed }

/** MyDex: every species, found or not, with the user's progress and sightings. */
@HiltViewModel
class DexViewModel @Inject constructor(
    private val birds: BirdRepository,
    private val sightings: SightingRepository,
    auth: AuthRepository,
    private val photoSaver: SightingPhotoSaver,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    private val refreshing = MutableStateFlow(false)
    private val refreshError = MutableStateFlow<ApiError?>(null)
    private val busyIds = MutableStateFlow<Set<String>>(emptySet())
    private val filter: Flow<DexFilter> = savedState
        .getStateFlow(KEY_FILTER, DexFilter.All.name)
        .map { saved -> DexFilter.entries.firstOrNull { it.name == saved } ?: DexFilter.All }
    private val _messages = Channel<DexMessage>(Channel.BUFFERED)
    val messages: Flow<DexMessage> = _messages.receiveAsFlow()

    private val entries = combine(birds.observeBirds(), sightings.observeSightings(), ::buildDexEntries)
    private val status = combine(refreshing, refreshError, ::Pair)

    val state: StateFlow<DexUiState> =
        combine(entries, filter, auth.sessionState, status, busyIds) { list, f, session, (isRefreshing, error), busy ->
            val foundCount = list.count { it.found }
            DexUiState(
                entries = list,
                filter = f,
                userName = (session as? SessionState.SignedIn)?.user?.name?.takeIf { it.isNotBlank() },
                cacheLoaded = true,
                refreshing = isRefreshing,
                refreshError = error,
                busySightingIds = busy,
                foundCount = foundCount,
                percent = completionPercent(foundCount, list.size),
                visibleEntries = list.filteredBy(f),
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DexUiState())

    init {
        refresh()
    }

    fun setFilter(value: DexFilter) {
        savedState[KEY_FILTER] = value.name
    }

    /** Refreshes birds and sightings together; reports the first failure. */
    fun refresh() {
        if (!refreshing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                supervisorScope {
                    val birdsResult = async { birds.refresh() }
                    val sightingsResult = async { sightings.refresh() }
                    refreshError.value = listOf(birdsResult.await(), sightingsResult.await())
                        .filterIsInstance<ApiResult.Failure>()
                        .firstOrNull()?.error
                }
            } finally {
                refreshing.value = false
            }
        }
    }

    /** Shares or unshares in the gallery (the website's globe button). */
    fun toggleShared(sighting: Sighting) = withBusy(sighting.id) {
        if (sightings.setPublic(sighting.id, !sighting.isPublic) is ApiResult.Failure) {
            _messages.send(DexMessage.ShareFailed)
        }
    }

    /** Saves a sighting's photo to Pictures/BirdDex, surviving tab switches. */
    fun savePhoto(sighting: Sighting) {
        val key = sighting.imageKey ?: return
        val day = sighting.seenAt?.atZone(ZoneId.systemDefault())?.toLocalDate()?.toString() ?: "photo"
        val fileName = PhotoSaver.fileName(sighting.slug, day, key)
        withBusy(sighting.id) {
            val saved = photoSaver.save(key, sighting.imageUrl, fileName)
            _messages.send(if (saved) DexMessage.PhotoSaved else DexMessage.PhotoSaveFailed)
        }
    }

    /** Looks up a sighting by id (e.g. after a storage permission grant survives rotation) and saves its photo. */
    fun savePhotoById(sightingId: String) {
        val current = state.value.entries
            .asSequence()
            .flatMap { it.sightings.asSequence() }
            .firstOrNull { it.id == sightingId }
        if (current != null) {
            savePhoto(current)
            return
        }
        viewModelScope.launch {
            val sighting = sightings.observeSightings().first().firstOrNull { it.id == sightingId }
                ?: return@launch
            savePhoto(sighting)
        }
    }

    /** Permanently deletes a sighting and its photo; the UI confirms first. */
    fun delete(sighting: Sighting) = withBusy(sighting.id) {
        _messages.send(
            if (sightings.delete(sighting.id) is ApiResult.Success) DexMessage.Deleted else DexMessage.DeleteFailed,
        )
    }

    private fun withBusy(id: String, block: suspend () -> Unit) {
        var claimed = false
        busyIds.update { current ->
            claimed = id !in current
            if (claimed) current + id else current
        }
        if (!claimed) return
        viewModelScope.launch {
            try {
                block()
            } finally {
                busyIds.update { it - id }
            }
        }
    }

    private companion object {
        const val KEY_FILTER = "dex_filter"
    }
}
