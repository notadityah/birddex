package com.birddex.app.ui.account

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.birddex.app.BuildConfig
import com.birddex.app.R
import com.birddex.app.data.auth.AuthUser
import com.birddex.app.data.auth.SessionState
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.components.LocalSnackbarHostState
import com.birddex.app.ui.components.formatMonthYear
import com.birddex.app.ui.theme.BirdDexTheme
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Account tab (website: AccountPage.vue; only reachable when signed in, the session gate
 * handles signed out): profile, gallery anonymity, "How it works", feedback, "Reset
 * Collection" and sign out. The website's Change Password isn't here yet. Feedback and "How
 * it works" live here rather than in a floating button and the sidebar (the website's), since
 * the app has neither.
 */
@Composable
fun AccountScreen(
    /** "How it works": the first-run welcome again. */
    onShowWelcome: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val signingOut by viewModel.signingOut.collectAsStateWithLifecycle()
    val anonymity by viewModel.anonymity.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val resetting by viewModel.resetting.collectAsStateWithLifecycle()
    val feedback by viewModel.feedback.collectAsStateWithLifecycle()
    val snackbarHostState = LocalSnackbarHostState.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val resources = LocalResources.current

    LaunchedEffect(viewModel, lifecycleOwner, resources, snackbarHostState) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.Main.immediate) {
                viewModel.messages.collect { message ->
                    val textRes = when (message) {
                        AccountMessage.SettingFailed -> R.string.account_setting_failed
                        AccountMessage.ResetDone -> R.string.account_reset_done
                        AccountMessage.ResetFailed -> R.string.account_reset_failed
                    }
                    val text = resources.getString(textRes)
                    snackbarHostState?.let { host ->
                        launch {
                            host.currentSnackbarData?.dismiss()
                            host.showSnackbar(text)
                        }
                    }
                }
            }
        }
    }

    feedback?.let {
        FeedbackSheet(
            state = it,
            onSend = viewModel::sendFeedback,
            onDismiss = viewModel::closeFeedback,
            onClearError = viewModel::clearFeedbackError,
        )
    }

    AccountContent(
        session = session,
        offline = offline,
        signingOut = signingOut,
        anonymity = anonymity,
        stats = stats,
        resetting = resetting,
        onRefresh = viewModel::refresh,
        onToggleAnonymous = viewModel::toggleAnonymous,
        onRetrySettings = viewModel::loadSettings,
        onShowWelcome = onShowWelcome,
        onOpenFeedback = viewModel::openFeedback,
        onResetCollection = viewModel::resetCollection,
        onSignOut = viewModel::signOut,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountContent(
    session: SessionState,
    offline: Boolean,
    signingOut: Boolean,
    anonymity: AnonymitySetting,
    stats: AccountStats,
    resetting: Boolean,
    onRefresh: () -> Unit,
    onToggleAnonymous: () -> Unit,
    onRetrySettings: () -> Unit,
    onShowWelcome: () -> Unit,
    onOpenFeedback: () -> Unit,
    onResetCollection: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val layoutDirection = LocalLayoutDirection.current
    val systemAndCutoutInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val topBarInsets = systemAndCutoutInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.account_title),
                        modifier = Modifier.semantics { heading() },
                    )
                },
                windowInsets = topBarInsets,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = systemAndCutoutInsets,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                )
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = 16.dp + innerPadding.calculateBottomPadding(),
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (session) {
                    // Saved session not confirmed yet (launch check still running, or offline).
                    SessionState.Unknown -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (offline) {
                            Offline(onRetry = onRefresh)
                            OutlinedButton(
                                onClick = onSignOut,
                                enabled = !signingOut,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(if (signingOut) R.string.signing_out else R.string.sign_out))
                            }
                        } else {
                            val loadingDescription = stringResource(R.string.a11y_loading_account)
                            CircularProgressIndicator(
                                modifier = Modifier.semantics { contentDescription = loadingDescription },
                            )
                        }
                    }
                    is SessionState.SignedIn -> {
                        ProfileCard(session.user, stats)
                        GallerySettings(anonymity, onToggle = onToggleAnonymous, onRetry = onRetrySettings)
                        // Website: "How it works" in the sidebar re-opens the welcome.
                        ActionCard(R.string.account_help_title, R.string.account_help_body, R.string.account_help_open, onShowWelcome)
                        // Website: the floating feedback button.
                        ActionCard(R.string.feedback_card_title, R.string.feedback_card_body, R.string.feedback_open, onOpenFeedback)
                        DangerZone(sightingCount = stats.sightings, resetting = resetting, onReset = onResetCollection)
                        OutlinedButton(onClick = onSignOut, enabled = !signingOut, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(if (signingOut) R.string.signing_out else R.string.sign_out))
                        }
                    }
                    SessionState.SignedOut -> Unit // the session gate is already switching to sign-in
                }
                if (BuildConfig.DEBUG) {
                    Text(
                        stringResource(R.string.build_info, BuildConfig.BASE_URL, BuildConfig.BUILD_TYPE, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileCard(user: AuthUser, stats: AccountStats) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                        .padding(8.dp)
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        (user.name.ifBlank { user.email }).trim().firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        user.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        user.email,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (user.emailVerified) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(
                                painterResource(R.drawable.ic_check_circle_outlined),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(stringResource(R.string.account_verified), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        Text(stringResource(R.string.account_unverified), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val statStyle = MaterialTheme.typography.bodyMedium
                val statColor = MaterialTheme.colorScheme.onSurfaceVariant
                user.createdAt?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let {
                    Text(stringResource(R.string.account_member_since, formatMonthYear(it)), style = statStyle, color = statColor)
                }
                Text(pluralStringResource(R.plurals.account_found, stats.total, stats.found, stats.total), style = statStyle, color = statColor)
                Text(stringResource(R.string.account_shared, stats.shared), style = statStyle, color = statColor)
            }
        }
    }
}

/** "Appear as Anonymous in gallery" (website: Gallery Settings). */
@Composable
internal fun GallerySettings(setting: AnonymitySetting, onToggle: () -> Unit, onRetry: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.account_gallery_settings),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            val enabled = setting.anonymous != null && !setting.saving
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .toggleable(value = setting.anonymous == true, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() })
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.account_anonymous), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.account_anonymous_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (setting.loading || setting.saving) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
                Switch(checked = setting.anonymous == true, onCheckedChange = null, enabled = enabled)
            }
            if (setting.loadFailed) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.account_settings_load_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                }
            }
        }
    }
}

/** A title, a line about it, and a button: "How it works" and "Feedback". */
@Composable
private fun ActionCard(@StringRes title: Int, @StringRes body: Int, @StringRes button: Int, onClick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    stringResource(body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onClick) { Text(stringResource(button)) }
        }
    }
}

/**
 * Website: Danger Zone. "Reset Collection" asks first in a dialog (the website confirms
 * inline), since it can't be undone. Deleting the account is by request only, as on the
 * website: the server doesn't allow self-service deletion.
 */
@Composable
private fun DangerZone(sightingCount: Int, resetting: Boolean, onReset: () -> Unit) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val error = MaterialTheme.colorScheme.error

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.account_reset_confirm_title)) },
            text = { Text(pluralStringResource(R.plurals.account_reset_confirm_body, sightingCount, sightingCount)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = false
                        onReset()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = error),
                ) { Text(stringResource(R.string.account_reset_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    OutlinedCard(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, error.copy(alpha = 0.4f))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.account_danger_zone),
                style = MaterialTheme.typography.titleMedium,
                color = error,
                modifier = Modifier.semantics { heading() },
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.account_reset_title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.account_reset_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val resetEnabled = !resetting
                OutlinedButton(
                    onClick = { confirming = true },
                    enabled = resetEnabled,
                    border = if (resetEnabled) {
                        BorderStroke(1.dp, error.copy(alpha = 0.6f))
                    } else {
                        ButtonDefaults.outlinedButtonBorder(enabled = false)
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
                ) {
                    Text(stringResource(if (resetting) R.string.account_resetting else R.string.account_reset))
                }
            }
            HorizontalDivider(color = error.copy(alpha = 0.2f))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.account_delete_title), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.account_delete_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Offline(onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.account_offline),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@BirdDexPreview
@Composable
private fun AccountSignedInPreview() {
    val previewUser = AuthUser(
        id = "preview-user",
        name = "Jane Doe",
        email = "jane@example.com",
        emailVerified = true,
        createdAt = "2026-03-15T00:00:00Z",
    )
    BirdDexTheme {
        AccountContent(
            session = SessionState.SignedIn(previewUser),
            offline = false,
            signingOut = false,
            anonymity = AnonymitySetting(anonymous = false),
            stats = AccountStats(found = 14, total = 36, shared = 6, sightings = 21),
            resetting = false,
            onRefresh = {},
            onToggleAnonymous = {},
            onRetrySettings = {},
            onShowWelcome = {},
            onOpenFeedback = {},
            onResetCollection = {},
            onSignOut = {},
        )
    }
}

@BirdDexPreview
@Composable
private fun AccountOfflinePreview() {
    BirdDexTheme {
        AccountContent(
            session = SessionState.Unknown,
            offline = true,
            signingOut = false,
            anonymity = AnonymitySetting(),
            stats = AccountStats(),
            resetting = false,
            onRefresh = {},
            onToggleAnonymous = {},
            onRetrySettings = {},
            onShowWelcome = {},
            onOpenFeedback = {},
            onResetCollection = {},
            onSignOut = {},
        )
    }
}
