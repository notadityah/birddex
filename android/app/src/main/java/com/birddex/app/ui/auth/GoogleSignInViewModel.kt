package com.birddex.app.ui.auth

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.birddex.app.data.auth.AuthError
import com.birddex.app.data.auth.AuthRepository
import com.birddex.app.data.auth.AuthResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface GoogleSignInError {
    data object NoGoogleAccount : GoogleSignInError
    /** Google gave a token but the BirdDex server refused it. */
    data class Server(val error: AuthError) : GoogleSignInError
    /** Credential Manager / Google Play services failed before we had a token. */
    data object DeviceFailure : GoogleSignInError
}

data class GoogleSignInUiState(
    val loading: Boolean = false,
    val error: GoogleSignInError? = null,
    val signedIn: Boolean = false,
)

/** The "Continue with Google" button's state, shared by the sign-in and register screens. */
@HiltViewModel
class GoogleSignInViewModel @Inject constructor(
    private val auth: AuthRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(GoogleSignInUiState())
    val state: StateFlow<GoogleSignInUiState> = _state.asStateFlow()

    private var signInJob: Job? = null

    /**
     * Call when the Google sheet is about to open. Returns false if a Google sign-in attempt
     * is already in progress.
     */
    fun onStarted(): Boolean {
        if (_state.value.loading || signInJob?.isActive == true) return false
        _state.update { it.copy(loading = true, error = null) }
        return true
    }

    /**
     * Resets loading if the coroutine awaiting the Google sheet is cancelled (e.g. on rotation)
     * before a token was handed off to the server sign-in job.
     */
    fun onCancelled() {
        if (signInJob?.isActive == true) return
        _state.update { it.copy(loading = false) }
    }

    fun onIdTokenResult(result: GoogleIdTokenResult) {
        if (signInJob?.isActive == true) return
        when (result) {
            is GoogleIdTokenResult.Token -> {
                _state.update { it.copy(loading = true, error = null) }
                signInJob = viewModelScope.launch {
                    val signIn = auth.signInWithGoogle(result.idToken)
                    _state.update {
                        when (signIn) {
                            is AuthResult.Success -> it.copy(loading = false, signedIn = true)
                            is AuthResult.Failure -> it.copy(loading = false, error = GoogleSignInError.Server(signIn.error))
                        }
                    }
                }
            }
            GoogleIdTokenResult.Cancelled -> _state.update { it.copy(loading = false) }
            // signedIn is informational: the session gate reacts to the new session itself.
            GoogleIdTokenResult.NoGoogleAccount ->
                _state.update { it.copy(loading = false, error = GoogleSignInError.NoGoogleAccount) }
            is GoogleIdTokenResult.Failed -> {
                Log.w("GoogleSignIn", "Credential Manager failed: ${result.reason}")
                _state.update { it.copy(loading = false, error = GoogleSignInError.DeviceFailure) }
            }
        }
    }
}
