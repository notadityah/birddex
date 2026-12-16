package com.birddex.app.data.sightings

import android.database.sqlite.SQLiteException
import android.util.Log
import com.birddex.app.data.auth.AuthRepository
import com.birddex.app.data.auth.SessionExpiry
import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.network.ApiError
import com.birddex.app.data.network.ApiResult
import com.birddex.app.data.network.BirdDexApi
import com.birddex.app.data.network.SetPublicRequest
import com.birddex.app.data.network.apiCall
import com.birddex.app.data.network.map
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The signed-in user's sightings, offline first like the birds. The saved copy is wiped on
 * sign-out by UserDataCleaner.
 */
interface SightingRepository {

    /** Saved sightings, newest first; empty until the first successful [refresh]. */
    fun observeSightings(): Flow<List<Sighting>>

    /**
     * Downloads the user's sightings and replaces the saved copy. On failure the saved copy
     * is kept; a 401 also signs the app out (UnauthorizedInterceptor).
     */
    suspend fun refresh(): ApiResult<Unit>

    /**
     * Shares or unshares a sighting in the gallery. Optimistic like the website: the saved
     * copy changes at once and is put back if the server refuses.
     */
    suspend fun setPublic(id: String, isPublic: Boolean): ApiResult<Unit>

    /**
     * Permanently deletes a sighting and its photo on the server, then from the saved copy.
     * Not optimistic: nothing disappears unless the server confirms.
     */
    suspend fun delete(id: String): ApiResult<Unit>

    /**
     * Saves a new sighting with its photo (a JPEG), then refreshes the saved copy so it shows
     * in the Dex (website: DetectPage.vue `saveSighting`). If the photo can't be uploaded,
     * the new sighting is deleted again, so a retry doesn't leave a photo-less duplicate.
     */
    suspend fun create(birdId: Int, notes: String?, isPublic: Boolean, photoJpeg: ByteArray): ApiResult<Unit>

    /**
     * Permanently deletes all the user's sightings and photos on the server ("Reset
     * Collection"), then the saved copy. Returns how many the server deleted.
     */
    suspend fun deleteAll(): ApiResult<Int>
}

@Singleton
class OfflineFirstSightingRepository internal constructor(
    private val api: BirdDexApi,
    private val dao: SightingDao,
    private val auth: AuthRepository,
    private val json: Json,
    private val sessionGeneration: () -> Long,
) : SightingRepository {

    @Inject
    constructor(
        api: BirdDexApi,
        dao: SightingDao,
        auth: AuthRepository,
        json: Json,
        sessionExpiry: SessionExpiry,
    ) : this(api, dao, auth, json, sessionExpiry::currentSessionGeneration)

    internal constructor(
        api: BirdDexApi,
        dao: SightingDao,
        auth: AuthRepository,
        json: Json,
    ) : this(api, dao, auth, json, { 0L })

    private data class PendingPublic(val token: Long, val isPublic: Boolean)

    private val dbMutex = Mutex()
    private var mutationVersion = 0L
    private val pendingPublic = mutableMapOf<String, PendingPublic>()

    override fun observeSightings(): Flow<List<Sighting>> =
        dao.observeAll().map { rows -> rows.map { it.toSighting() } }

    override suspend fun refresh(): ApiResult<Unit> {
        val startState = auth.sessionState.value
        val startGeneration = sessionGeneration()
        val startMutationVersion = dbMutex.withLock { mutationVersion }
        return when (val result = apiCall(json) { api.getSightings() }) {
            is ApiResult.Failure -> result
            is ApiResult.Success -> dbMutex.withLock {
                // Signed out or switched accounts while the download was running: don't write
                // the previous account's sightings into the local copy.
                if (!canCommitRefresh(startState, startGeneration)) {
                    return@withLock ApiResult.Success(Unit)
                }
                // A local mutation (share toggle or delete) started or completed while this
                // download was running: skip overwriting it with a stale snapshot.
                if (mutationVersion != startMutationVersion) {
                    return@withLock ApiResult.Success(Unit)
                }
                val entities = result.value.map { sighting ->
                    val entity = sighting.toEntity()
                    pendingPublic[entity.id]?.let { entity.copy(isPublic = it.isPublic) } ?: entity
                }
                safeDbWrite { dao.replaceAll(entities) }
            }
        }
    }

    override suspend fun setPublic(id: String, isPublic: Boolean): ApiResult<Unit> {
        var token = 0L
        val applied = dbMutex.withLock {
            token = ++mutationVersion
            pendingPublic[id] = PendingPublic(token, isPublic)
            safeDbWrite { dao.setPublic(id, isPublic) }
        }
        if (applied is ApiResult.Failure) {
            dbMutex.withLock {
                if (pendingPublic[id]?.token == token) pendingPublic.remove(id)
            }
            return applied
        }
        val result = try {
            apiCall(json) { api.setSightingPublic(id, SetPublicRequest(isPublic)) }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                dbMutex.withLock {
                    if (pendingPublic[id]?.token == token) {
                        pendingPublic.remove(id)
                        mutationVersion++
                        safeDbWrite { dao.setPublic(id, !isPublic) }
                    }
                }
            }
            throw e
        }
        dbMutex.withLock {
            val isLatest = pendingPublic[id]?.token == token
            if (isLatest) pendingPublic.remove(id)
            mutationVersion++
            when {
                result is ApiResult.Success -> Unit
                result.isNotFound() -> safeDbWrite { dao.delete(id) } // deleted elsewhere (e.g. on the website)
                isLatest -> safeDbWrite { dao.setPublic(id, !isPublic) } // roll back
            }
        }
        return result
    }

    override suspend fun delete(id: String): ApiResult<Unit> {
        val result = apiCall(json) { api.deleteSighting(id) }
        // 404: already gone on the server, so it should go from the phone too.
        if (result is ApiResult.Success || result.isNotFound()) {
            dbMutex.withLock {
                pendingPublic.remove(id)
                mutationVersion++
                safeDbWrite { dao.delete(id) }
            }
        }
        return if (result.isNotFound()) ApiResult.Success(Unit) else result
    }

    override suspend fun create(birdId: Int, notes: String?, isPublic: Boolean, photoJpeg: ByteArray): ApiResult<Unit> {
        val request = CreateSightingRequest(birdId = birdId, imageExt = "jpg", notes = notes, public = isPublic)
        val created = when (val result = apiCall(json) { api.createSighting(request) }) {
            is ApiResult.Failure -> return result
            is ApiResult.Success -> result.value
        }
        val uploaded = try {
            created.uploadUrl?.let { url ->
                apiCall(json) { api.uploadPhoto(url, photoJpeg.toRequestBody(JPEG)) }
            } ?: ApiResult.Failure(ApiError.Unexpected("No upload URL")) // always sent when imageExt is
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                // Best effort: remove the photo-less sighting if cancelled before upload finishes.
                withTimeoutOrNull(COMPENSATING_DELETE_TIMEOUT_MS) {
                    apiCall(json) { api.deleteSighting(created.id) }
                }
            }
            throw e
        }
        if (uploaded is ApiResult.Failure) {
            // Best effort: if this fails too (offline), the photo-less sighting stays, as on the website.
            withContext(NonCancellable) {
                withTimeoutOrNull(COMPENSATING_DELETE_TIMEOUT_MS) {
                    apiCall(json) { api.deleteSighting(created.id) }
                }
            }
            return uploaded
        }
        // Saved either way; if this refresh fails, the Dex picks the sighting up next time.
        refresh()
        return ApiResult.Success(Unit)
    }

    override suspend fun deleteAll(): ApiResult<Int> {
        val result = apiCall(json) { api.deleteAllSightings() }
        if (result is ApiResult.Success) {
            dbMutex.withLock {
                pendingPublic.clear()
                mutationVersion++
                safeDbWrite { dao.deleteAll() }
            }
        }
        return result.map { it.deleted }
    }

    private fun canCommitRefresh(startState: SessionState, startGeneration: Long): Boolean {
        val currentState = auth.sessionState.value
        if (startState == SessionState.SignedOut || currentState == SessionState.SignedOut) return false
        if (sessionGeneration() != startGeneration) return false
        if (startState is SessionState.SignedIn) {
            return currentState is SessionState.SignedIn && currentState.user.id == startState.user.id
        }
        return true
    }

    private suspend fun safeDbWrite(block: suspend () -> Unit): ApiResult<Unit> = try {
        block()
        ApiResult.Success(Unit)
    } catch (e: SQLiteException) {
        Log.w(TAG, "Couldn't update local sightings cache", e)
        ApiResult.Failure(ApiError.Unexpected("Couldn't update local sightings"))
    }

    private fun ApiResult<*>.isNotFound() =
        this is ApiResult.Failure && (error as? ApiError.Http)?.code == 404

    private companion object {
        const val TAG = "SightingRepository"
        const val COMPENSATING_DELETE_TIMEOUT_MS = 5_000L
        val JPEG = "image/jpeg".toMediaType()
    }
}
