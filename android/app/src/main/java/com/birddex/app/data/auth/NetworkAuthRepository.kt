package com.birddex.app.data.auth

import com.birddex.app.data.network.AuthApi
import com.birddex.app.data.network.PersistentCookieJar
import com.birddex.app.data.network.UnexpectedHtmlResponseException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import retrofit2.Response

/**
 * [AuthRepository] over better-auth's HTTP API. The session itself is the cookie in
 * [cookieJar]; this class keeps [sessionState] in step with it.
 *
 * @param verifyCallbackUrl where email-verification links land in a browser (the website's
 *   /login, like the web app). With the app installed, the links open the app instead
 *   (App Links, [EmailLink]).
 * @param resetPasswordUrl the website page that password-reset links open in a browser.
 */
class NetworkAuthRepository(
    private val api: AuthApi,
    private val cookieJar: PersistentCookieJar,
    private val json: Json,
    private val verifyCallbackUrl: String,
    private val resetPasswordUrl: String,
    private val sessionExpiry: SessionExpiry,
    private val signOutTimeoutMs: Long = SIGN_OUT_TIMEOUT_MS,
) : AuthRepository {

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Unknown)
    override val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    // Serializes all reads and writes of (sessionGeneration, _sessionState) atomically.
    private val stateLock = Any()
    private var sessionGeneration: Long = 0L

    init {
        sessionExpiry.register(
            currentGeneration = ::currentGeneration,
            onSessionExpired = ::onSessionExpired,
        )
    }

    private fun currentGeneration(): Long = synchronized(stateLock) { sessionGeneration }

    override suspend fun restoreSession(): Boolean {
        val stored = withContext(Dispatchers.IO) {
            // "__Secure-better-auth.session_token" over HTTPS, without the prefix over HTTP.
            cookieJar.hasCookie { it.name.endsWith(SESSION_COOKIE) }
        }
        if (!stored) {
            synchronized(stateLock) {
                if (_sessionState.value == SessionState.Unknown) {
                    _sessionState.value = SessionState.SignedOut
                }
            }
        }
        return stored
    }

    /** A 401 from the API (OkHttp thread): forget the dead session unless a newer session replaced it. */
    private fun onSessionExpired(expectedGeneration: Long) {
        val newGeneration = synchronized(stateLock) {
            if (_sessionState.value == SessionState.SignedOut) return
            if (sessionGeneration != expectedGeneration) return
            ++sessionGeneration
        }
        cookieJar.clear()
        synchronized(stateLock) {
            if (sessionGeneration == newGeneration) {
                _sessionState.value = SessionState.SignedOut
                sessionExpiry.notifySignedOut(newGeneration)
            }
        }
    }

    override suspend fun refreshSession(): AuthResult<AuthUser?> {
        val generation = currentGeneration()
        val result = call { api.getSession() }.then { body ->
            if (body is JsonNull) null else json.decodeFromJsonElement(SessionResponse.serializer(), body).user
        }
        if (result is AuthResult.Success) {
            val user = result.value
            if (user != null) {
                synchronized(stateLock) {
                    if (sessionGeneration == generation) {
                        _sessionState.value = SessionState.SignedIn(user)
                    }
                }
            } else {
                val newGeneration = synchronized(stateLock) {
                    if (sessionGeneration != generation) null else ++sessionGeneration
                }
                if (newGeneration != null) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        cookieJar.clear()
                        synchronized(stateLock) {
                            if (sessionGeneration == newGeneration) {
                                _sessionState.value = SessionState.SignedOut
                                sessionExpiry.notifySignedOut(newGeneration)
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    override suspend fun signIn(email: String, password: String): AuthResult<AuthUser> {
        val result = call { api.signInEmail(SignInEmailRequest(email.trim(), password, rememberMe = true)) }
            .then { it.user }
        if (result is AuthResult.Success) {
            synchronized(stateLock) {
                sessionGeneration++
                _sessionState.value = SessionState.SignedIn(result.value)
            }
        }
        return result
    }

    override suspend fun signInWithGoogle(idToken: String): AuthResult<AuthUser> {
        val request = SocialIdTokenSignInRequest(provider = "google", idToken = SocialIdTokenSignInRequest.IdToken(idToken))
        val result = call { api.signInSocial(request) }.then { it.user }
        if (result is AuthResult.Success) {
            synchronized(stateLock) {
                sessionGeneration++
                _sessionState.value = SessionState.SignedIn(result.value)
            }
        }
        return result
    }

    override suspend fun signUp(name: String, email: String, password: String): AuthResult<Unit> =
        call { api.signUpEmail(SignUpEmailRequest(name.trim(), email.trim(), password, verifyCallbackUrl)) }
            .then { }

    override suspend fun resendVerificationEmail(email: String): AuthResult<Unit> =
        call { api.sendVerificationEmail(SendVerificationEmailRequest(email.trim(), verifyCallbackUrl)) }
            .then { it.close() }

    override suspend fun requestPasswordReset(email: String): AuthResult<Unit> =
        call { api.requestPasswordReset(RequestPasswordResetRequest(email.trim(), resetPasswordUrl)) }
            .then { it.close() }

    override suspend fun verifyEmail(token: String): AuthResult<Unit> =
        call(emailLink = true) { api.verifyEmail(token) }.then { it.close() }

    override suspend fun resetPassword(token: String, newPassword: String): AuthResult<Unit> =
        call(emailLink = true) { api.resetPassword(ResetPasswordRequest(newPassword = newPassword, token = token)) }
            .then { it.close() }

    override suspend fun signOut() {
        try {
            // Best effort on the server (it also expires the cookie); local sign-out always happens.
            withTimeoutOrNull(signOutTimeoutMs) {
                (call { api.signOut() } as? AuthResult.Success)?.value?.close()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                val newGeneration = synchronized(stateLock) { ++sessionGeneration }
                cookieJar.clear()
                synchronized(stateLock) {
                    if (sessionGeneration == newGeneration) {
                        _sessionState.value = SessionState.SignedOut
                        sessionExpiry.notifySignedOut(newGeneration)
                    }
                }
            }
        }
    }

    private companion object {
        const val SESSION_COOKIE = "better-auth.session_token"
        const val SIGN_OUT_TIMEOUT_MS = 5_000L
    }

    /**
     * Runs one API call and turns every outcome into an [AuthResult]. [emailLink]: the call
     * comes from an email link, so token errors mean the link is no good ([mapAuthError]).
     */
    private suspend fun <T : Any> call(emailLink: Boolean = false, request: suspend () -> Response<T>): AuthResult<T> = try {
        val response = request()
        val body = response.body()
        when {
            !response.isSuccessful -> {
                val errorBody = runCatching { response.errorBody()?.string() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                AuthResult.Failure(mapAuthError(response.code(), errorBody, json, emailLink))
            }
            body == null -> AuthResult.Failure(AuthError.Unexpected(response.code(), "Empty response"))
            else -> AuthResult.Success(body)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: UnexpectedHtmlResponseException) {
        AuthResult.Failure(AuthError.Unexpected(null, e.message))
    } catch (e: IOException) {
        AuthResult.Failure(AuthError.Network)
    } catch (e: SerializationException) {
        AuthResult.Failure(AuthError.Unexpected(null, "Unreadable response from server"))
    }

    /** Maps a success value; a body that doesn't parse becomes [AuthError.Unexpected]. */
    private inline fun <T, R> AuthResult<T>.then(transform: (T) -> R): AuthResult<R> = when (this) {
        is AuthResult.Failure -> this
        is AuthResult.Success -> try {
            AuthResult.Success(transform(value))
        } catch (e: SerializationException) {
            AuthResult.Failure(AuthError.Unexpected(null, "Unreadable response from server"))
        } catch (e: IllegalArgumentException) {
            AuthResult.Failure(AuthError.Unexpected(null, "Unreadable response from server"))
        }
    }
}
