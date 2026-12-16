package com.birddex.app.ui.auth

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.birddex.app.data.auth.AuthError
import com.birddex.app.data.auth.AuthRepository
import com.birddex.app.data.auth.AuthResult
import com.birddex.app.ui.navigation.ForgotPasswordRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ForgotPasswordUiState(
    val email: String = "",
    @StringRes val emailError: Int? = null,
    val loading: Boolean = false,
    val error: AuthError? = null,
    /** The address the reset link went to; non-null switches the screen to "check your inbox". */
    val sentTo: String? = null,
)

@HiltViewModel
class ForgotPasswordViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    // ForgotPasswordRoute.email (also survives process death); falls back to raw key in pure JVM
    // tests where Navigation's Bundle-backed RouteDecoder returns null.
    private val initialEmail: String = runCatching { savedStateHandle.toRoute<ForgotPasswordRoute>().email }
        .getOrNull()
        ?: savedStateHandle.get<String>(KEY_EMAIL).orEmpty()

    private val _state = MutableStateFlow(
        ForgotPasswordUiState(
            email = initialEmail,
            sentTo = savedStateHandle.get<String>(KEY_SENT_TO),
        ),
    )
    val state: StateFlow<ForgotPasswordUiState> = _state.asStateFlow()

    fun onEmailChange(value: String) {
        savedStateHandle[KEY_EMAIL] = value
        _state.update { it.copy(email = value, emailError = null, error = null) }
    }

    fun submit() {
        val current = _state.value
        if (current.loading) return
        val emailError = AuthValidation.email(current.email)
        if (emailError != null) {
            _state.update { it.copy(emailError = emailError) }
            return
        }
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val result = auth.requestPasswordReset(current.email)
            when (result) {
                is AuthResult.Success -> {
                    val sentAddress = current.email.trim()
                    savedStateHandle[KEY_SENT_TO] = sentAddress
                    _state.update { it.copy(loading = false, sentTo = sentAddress) }
                }
                is AuthResult.Failure -> _state.update { it.copy(loading = false, error = result.error) }
            }
        }
    }

    private companion object {
        const val KEY_EMAIL = "email"
        const val KEY_SENT_TO = "sent_to"
    }
}
