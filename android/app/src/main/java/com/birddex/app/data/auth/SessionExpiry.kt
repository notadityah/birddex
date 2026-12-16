package com.birddex.app.data.auth

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Lets the HTTP layer read the active session generation and report a 401 for the
 * generation that started the request, without the OkHttp client depending on
 * AuthRepository (which itself depends on OkHttp).
 */
@Singleton
class SessionExpiry @Inject constructor() {

    @Volatile private var generationProvider: () -> Long = { 0L }
    @Volatile private var listener: ((Long) -> Unit)? = null

    private val _signOutEvents = MutableSharedFlow<Long>(extraBufferCapacity = 64)

    /**
     * Non-conflated signal emitted with the new session generation whenever a session ends,
     * so cleanup never misses a rapid re-sign-in and can ignore stale out-of-order events.
     */
    val signOutEvents: SharedFlow<Long> = _signOutEvents.asSharedFlow()

    fun register(currentGeneration: () -> Long, onSessionExpired: (Long) -> Unit) {
        this.generationProvider = currentGeneration
        this.listener = onSessionExpired
    }

    /** Current monotonic session generation, captured before an API request starts. */
    fun currentSessionGeneration(): Long = generationProvider()

    /** Called from OkHttp threads when a request started in [requestGeneration] answers 401. */
    fun onSessionExpired(requestGeneration: Long) {
        listener?.invoke(requestGeneration)
    }

    /** Records that the current session ended at [generation] so local user data is wiped reliably. */
    fun notifySignedOut(generation: Long) {
        _signOutEvents.tryEmit(generation)
    }
}
