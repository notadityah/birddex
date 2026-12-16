package com.birddex.app.data

import android.content.Context
import android.util.Log
import coil3.SingletonImageLoader
import com.birddex.app.data.auth.AuthRepository
import com.birddex.app.data.auth.SessionExpiry
import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.detect.DetectPhotoStore
import com.birddex.app.data.sightings.SightingDao
import com.birddex.app.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Deletes the signed-in user's saved data (Room sightings, cached Detect photos, and Coil
 * memory/disk image caches) whenever the app becomes signed out or switches accounts, so the
 * next account on this phone never sees it. Started once from BirdDexApplication.
 */
@Singleton
class UserDataCleaner internal constructor(
    private val auth: AuthRepository,
    private val sightings: SightingDao,
    private val detectPhotos: DetectPhotoStore,
    private val scope: CoroutineScope,
    private val clearImageCache: suspend () -> Unit,
    private val signOutEvents: Flow<Long> = emptyFlow(),
    private val currentSessionGeneration: () -> Long = { 0L },
) {
    @Inject
    constructor(
        auth: AuthRepository,
        sightings: SightingDao,
        detectPhotos: DetectPhotoStore,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        sessionExpiry: SessionExpiry,
    ) : this(
        auth = auth,
        sightings = sightings,
        detectPhotos = detectPhotos,
        scope = scope,
        clearImageCache = { clearCoilCaches(context) },
        signOutEvents = sessionExpiry.signOutEvents,
        currentSessionGeneration = sessionExpiry::currentSessionGeneration,
    )

    private val cleanupMutex = Mutex()

    fun start() {
        scope.launch { run() }
    }

    /** Wipes all local user data, isolating failures so every step runs and collectors stay alive. */
    suspend fun clearNow() = cleanupMutex.withLock {
        runCleanupStep("sightings") { sightings.deleteAll() }
        runCleanupStep("detect photos") { detectPhotos.deleteAllExceptIo(emptySet()) }
        runCleanupStep("image cache") { clearImageCache() }
    }

    /** Runs until cancelled. Separate from [start] for tests. */
    suspend fun run() {
        var lastUserId: String? = null
        var cleanedWhileSignedOut = false
        var lastCleanedGeneration = -1L
        merge(
            auth.sessionState.map { Trigger.State(it) },
            signOutEvents.map { Trigger.SignedOutEvent(it) },
        ).collect { trigger ->
            when (trigger) {
                is Trigger.State -> when (val state = trigger.state) {
                    SessionState.Unknown -> Unit
                    SessionState.SignedOut -> {
                        lastUserId = null
                        if (!cleanedWhileSignedOut) {
                            cleanedWhileSignedOut = true
                            lastCleanedGeneration = maxOf(lastCleanedGeneration, currentSessionGeneration())
                            clearNow()
                        }
                    }
                    is SessionState.SignedIn -> {
                        val previousUserId = lastUserId
                        lastUserId = state.user.id
                        cleanedWhileSignedOut = false
                        // StateFlow conflation can skip SignedOut on rapid account switches.
                        if (previousUserId != null && previousUserId != state.user.id) {
                            lastCleanedGeneration = maxOf(lastCleanedGeneration, currentSessionGeneration())
                            clearNow()
                        }
                    }
                }
                is Trigger.SignedOutEvent -> {
                    if (trigger.generation <= lastCleanedGeneration) return@collect
                    lastCleanedGeneration = trigger.generation
                    val currentState = auth.sessionState.value
                    if (currentState == SessionState.SignedOut) {
                        cleanedWhileSignedOut = true
                    }
                    lastUserId = (currentState as? SessionState.SignedIn)?.user?.id
                    clearNow()
                }
            }
        }
    }

    private suspend fun runCleanupStep(name: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't clear $name on sign-out", e)
        }
    }

    private sealed interface Trigger {
        data class State(val state: SessionState) : Trigger
        data class SignedOutEvent(val generation: Long) : Trigger
    }

    private companion object {
        const val TAG = "UserDataCleaner"

        suspend fun clearCoilCaches(context: Context) {
            val loader = SingletonImageLoader.get(context)
            try {
                loader.memoryCache?.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't clear image memory cache on sign-out", e)
            }
            withContext(Dispatchers.IO) {
                loader.diskCache?.clear()
            }
        }
    }
}
