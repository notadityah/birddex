package com.birddex.app.ui.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.birddex.app.R
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.theme.BirdDexTheme

/**
 * Email/password or Google sign-in. On success there's nothing to navigate: the session gate
 * sees the new session and swaps this flow for the tabs.
 */
@Composable
fun LoginScreen(
    /** Null when this is the first screen of the sign-in flow (no back arrow). */
    onBack: (() -> Unit)?,
    onNeedsVerification: (email: String) -> Unit,
    onCreateAccount: () -> Unit,
    onForgotPassword: (email: String) -> Unit,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(state.outcome) {
        when (val outcome = state.outcome) {
            is LoginOutcome.NeedsVerification -> onNeedsVerification(outcome.email)
            LoginOutcome.SignedIn, null -> return@LaunchedEffect
        }
        viewModel.onOutcomeHandled()
    }

    LoginContent(
        state = state,
        onBack = onBack,
        onEmailChange = viewModel::onEmailChange,
        onPasswordChange = viewModel::onPasswordChange,
        onForgotPassword = { onForgotPassword(state.email.trim()) },
        onSubmit = {
            keyboard?.hide()
            viewModel.submit()
        },
        onCreateAccount = onCreateAccount,
        googleSignIn = { GoogleSignInSection() },
    )
}

@Composable
internal fun LoginContent(
    state: LoginUiState,
    onBack: (() -> Unit)?,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onForgotPassword: () -> Unit,
    onSubmit: () -> Unit,
    onCreateAccount: () -> Unit,
    googleSignIn: @Composable () -> Unit,
) {
    AuthScaffold(
        title = stringResource(R.string.login_title),
        subtitle = stringResource(R.string.login_subtitle),
        onBack = onBack,
    ) {
        AuthErrorBanner(state.error)
        AuthTextField(
            value = state.email,
            onValueChange = onEmailChange,
            label = R.string.field_email,
            placeholder = R.string.field_email_placeholder,
            error = state.emailError,
            contentType = ContentType.Username + ContentType.EmailAddress,
            keyboardType = KeyboardType.Email,
            enabled = !state.loading,
        )
        PasswordTextField(
            value = state.password,
            onValueChange = onPasswordChange,
            label = R.string.field_password,
            error = state.passwordError,
            contentType = ContentType.Password,
            enabled = !state.loading,
            onDone = onSubmit,
        )
        // Like the website: right-aligned link between the password field and the button.
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextButton(
                onClick = onForgotPassword,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
            ) {
                Text(stringResource(R.string.forgot_password))
            }
        }
        LoadingButton(
            text = stringResource(R.string.sign_in),
            loadingText = stringResource(R.string.signing_in),
            loading = state.loading,
            onClick = onSubmit,
        )
        googleSignIn()
        AuthLinkRow(
            prompt = stringResource(R.string.login_no_account),
            action = stringResource(R.string.sign_up),
            onClick = onCreateAccount,
        )
    }
}

@BirdDexPreview
@Composable
private fun LoginContentPreview() {
    BirdDexTheme {
        LoginContent(
            state = LoginUiState(email = "jane@example.com"),
            onBack = null,
            onEmailChange = {},
            onPasswordChange = {},
            onForgotPassword = {},
            onSubmit = {},
            onCreateAccount = {},
            googleSignIn = { GoogleSignInContent(GoogleSignInUiState(), onSignInClick = {}) },
        )
    }
}
