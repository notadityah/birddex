package com.birddex.app.ui.auth

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.birddex.app.R
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.theme.BirdDexTheme

/**
 * Create an account with email and password (ends on the "check your inbox" screen), or
 * continue with Google, which signs straight in (the session gate then shows the tabs).
 */
@Composable
fun RegisterScreen(
    onBack: () -> Unit,
    onRegistered: (email: String) -> Unit,
    onSignIn: () -> Unit,
    viewModel: RegisterViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(state.registeredEmail) {
        val email = state.registeredEmail ?: return@LaunchedEffect
        onRegistered(email)
        viewModel.onRegisteredHandled()
    }

    RegisterContent(
        state = state,
        onBack = onBack,
        onNameChange = viewModel::onNameChange,
        onEmailChange = viewModel::onEmailChange,
        onPasswordChange = viewModel::onPasswordChange,
        onConfirmPasswordChange = viewModel::onConfirmPasswordChange,
        onSubmit = {
            keyboard?.hide()
            viewModel.submit()
        },
        onSignIn = onSignIn,
        googleSignIn = { GoogleSignInSection() },
    )
}

@Composable
internal fun RegisterContent(
    state: RegisterUiState,
    onBack: () -> Unit,
    onNameChange: (String) -> Unit,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSignIn: () -> Unit,
    googleSignIn: @Composable () -> Unit,
) {
    AuthScaffold(
        title = stringResource(R.string.register_title),
        subtitle = stringResource(R.string.register_subtitle),
        onBack = onBack,
    ) {
        AuthErrorBanner(state.error)
        AuthTextField(
            value = state.name,
            onValueChange = onNameChange,
            label = R.string.field_name,
            placeholder = R.string.field_name_placeholder,
            error = state.nameError,
            contentType = ContentType.PersonFullName,
            keyboardType = KeyboardType.Text,
            enabled = !state.loading,
            capitalization = KeyboardCapitalization.Words,
        )
        AuthTextField(
            value = state.email,
            onValueChange = onEmailChange,
            label = R.string.field_email,
            placeholder = R.string.field_email_placeholder,
            error = state.emailError,
            contentType = ContentType.NewUsername + ContentType.EmailAddress,
            keyboardType = KeyboardType.Email,
            enabled = !state.loading,
        )
        PasswordTextField(
            value = state.password,
            onValueChange = onPasswordChange,
            label = R.string.field_password,
            error = state.passwordError,
            contentType = ContentType.NewPassword,
            enabled = !state.loading,
            imeAction = ImeAction.Next,
        )
        PasswordTextField(
            value = state.confirmPassword,
            onValueChange = onConfirmPasswordChange,
            label = R.string.field_confirm_password,
            error = state.confirmPasswordError,
            contentType = ContentType.NewPassword,
            enabled = !state.loading,
            showPasswordDescription = R.string.a11y_show_confirm_password,
            hidePasswordDescription = R.string.a11y_hide_confirm_password,
            onDone = onSubmit,
        )
        LoadingButton(
            text = stringResource(R.string.create_account),
            loadingText = stringResource(R.string.creating_account),
            loading = state.loading,
            onClick = onSubmit,
        )
        googleSignIn()
        AuthLinkRow(
            prompt = stringResource(R.string.register_have_account),
            action = stringResource(R.string.sign_in),
            onClick = onSignIn,
        )
    }
}

@BirdDexPreview
@Composable
private fun RegisterContentPreview() {
    BirdDexTheme {
        RegisterContent(
            state = RegisterUiState(name = "Jane Doe", email = "jane@example.com"),
            onBack = {},
            onNameChange = {},
            onEmailChange = {},
            onPasswordChange = {},
            onConfirmPasswordChange = {},
            onSubmit = {},
            onSignIn = {},
            googleSignIn = { GoogleSignInContent(GoogleSignInUiState(), onSignInClick = {}) },
        )
    }
}
