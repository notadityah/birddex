package com.birddex.app.ui.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.birddex.app.BuildConfig
import com.birddex.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * "or continue with" divider + Google button, as on the website's login and register pages.
 * After a successful sign-in the session gate swaps the sign-in flow for the tabs.
 */
@Composable
fun GoogleSignInSection(viewModel: GoogleSignInViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    GoogleSignInContent(
        state = state,
        onSignInClick = {
            if (state.loading) return@GoogleSignInContent
            val activity = context.findActivity()
            if (activity == null) {
                viewModel.onIdTokenResult(GoogleIdTokenResult.Failed("Missing Activity context"))
                return@GoogleSignInContent
            }
            if (!viewModel.onStarted()) return@GoogleSignInContent
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val result = try {
                    requestGoogleIdToken(activity, BuildConfig.GOOGLE_WEB_CLIENT_ID)
                } catch (e: CancellationException) {
                    viewModel.onCancelled()
                    throw e
                }
                viewModel.onIdTokenResult(result)
            }
        },
    )
}

@Composable
internal fun GoogleSignInContent(
    state: GoogleSignInUiState,
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val googleSignInDescription = stringResource(R.string.a11y_google_sign_in)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f))
            Text(
                stringResource(R.string.or_continue_with),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            HorizontalDivider(Modifier.weight(1f))
        }
        OutlinedButton(
            onClick = onSignInClick,
            enabled = !state.loading,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = googleSignInDescription },
        ) {
            if (state.loading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Image(painterResource(R.drawable.ic_google_logo), contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.google),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        state.error?.let { error ->
            Text(
                text = when (error) {
                    GoogleSignInError.NoGoogleAccount -> stringResource(R.string.google_no_account)
                    GoogleSignInError.DeviceFailure -> stringResource(R.string.google_failed)
                    is GoogleSignInError.Server -> authErrorMessage(error.error)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
