package com.birddex.app.ui.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.birddex.app.R
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.theme.BirdDexTheme

/**
 * Requests a password-reset email. The link in it opens [ResetPasswordScreen] (App Links),
 * or the website's reset page on a device without the app.
 */
@Composable
fun ForgotPasswordScreen(
    onBack: () -> Unit,
    onSignIn: (email: String) -> Unit,
    viewModel: ForgotPasswordViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    ForgotPasswordContent(
        state = state,
        onBack = onBack,
        onEmailChange = viewModel::onEmailChange,
        onSubmit = {
            keyboard?.hide()
            viewModel.submit()
        },
        onSignIn = onSignIn,
    )
}

@Composable
internal fun ForgotPasswordContent(
    state: ForgotPasswordUiState,
    onBack: () -> Unit,
    onEmailChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onSignIn: (email: String) -> Unit,
) {
    AuthScaffold(
        title = stringResource(R.string.forgot_title),
        subtitle = stringResource(R.string.forgot_subtitle),
        onBack = onBack,
    ) {
        val sentTo = state.sentTo
        if (sentTo != null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_check_circle_outlined),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(64.dp),
                )
            }
            Text(
                text = stringResource(R.string.forgot_sent, sentTo),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                stringResource(R.string.forgot_sent_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { onSignIn(sentTo) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.forgot_back_to_sign_in))
            }
        } else {
            AuthErrorBanner(state.error)
            AuthTextField(
                value = state.email,
                onValueChange = onEmailChange,
                label = R.string.field_email,
                placeholder = R.string.field_email_placeholder,
                error = state.emailError,
                contentType = ContentType.EmailAddress,
                keyboardType = KeyboardType.Email,
                enabled = !state.loading,
                imeAction = ImeAction.Done,
                onDone = onSubmit,
            )
            LoadingButton(
                text = stringResource(R.string.forgot_send),
                loadingText = stringResource(R.string.forgot_sending),
                loading = state.loading,
                onClick = onSubmit,
            )
            AuthLinkRow(
                prompt = stringResource(R.string.forgot_remember),
                action = stringResource(R.string.sign_in),
                onClick = { onSignIn(state.email.trim()) },
            )
        }
    }
}

@BirdDexPreview
@Composable
private fun ForgotPasswordContentPreview() {
    BirdDexTheme {
        ForgotPasswordContent(
            state = ForgotPasswordUiState(email = "jane@example.com"),
            onBack = {},
            onEmailChange = {},
            onSubmit = {},
            onSignIn = {},
        )
    }
}
