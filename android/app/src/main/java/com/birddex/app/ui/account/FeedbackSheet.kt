package com.birddex.app.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.birddex.app.R
import com.birddex.app.data.feedback.FeedbackCategory
import com.birddex.app.data.feedback.FeedbackRepository
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.theme.BirdDexTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The website's labels for each category (FeedbackButton.vue), in its order. */
private val FeedbackCategory.labelRes: Int
    get() = when (this) {
        FeedbackCategory.Bug -> R.string.feedback_bug
        FeedbackCategory.Detection -> R.string.feedback_detection
        FeedbackCategory.Suggestion -> R.string.feedback_suggestion
        FeedbackCategory.Other -> R.string.feedback_other
    }

/**
 * "Send Feedback" (website: FeedbackButton.vue's dialog): a category, a message of up to
 * 2000 characters, and Submit. "Thanks for your feedback!" closes itself after two seconds
 * (respecting accessibility timeout settings) or immediately via Done.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackSheet(
    state: FeedbackUiState,
    onSend: (FeedbackCategory, String) -> Unit,
    onDismiss: () -> Unit,
    onClearError: () -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val accessibilityManager = LocalAccessibilityManager.current
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var dismissing by remember { mutableStateOf(false) }

    fun dismissWithAnimation() {
        if (dismissing) return
        dismissing = true
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                dismissing = false
            }
            if (!sheetState.isVisible) {
                currentOnDismiss()
            }
        }
    }

    ModalBottomSheet(onDismissRequest = { currentOnDismiss() }, sheetState = sheetState) {
        if (state.sent) {
            LaunchedEffect(Unit) {
                val timeoutMs = accessibilityManager?.calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis = 2_000L,
                    containsIcons = true,
                    containsText = true,
                    containsControls = true,
                ) ?: 2_000L
                delay(timeoutMs)
                if (!dismissing) {
                    dismissing = true
                    try {
                        sheetState.hide()
                    } finally {
                        dismissing = false
                    }
                    if (!sheetState.isVisible) {
                        currentOnDismiss()
                    }
                }
            }
        }
        FeedbackSheetContent(
            state = state,
            onSend = onSend,
            onDismiss = ::dismissWithAnimation,
            onClearError = onClearError,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedbackSheetContent(
    state: FeedbackUiState,
    onSend: (FeedbackCategory, String) -> Unit,
    onDismiss: () -> Unit,
    onClearError: () -> Unit,
) {
    if (state.sent) {
        Sent(onDone = onDismiss)
        return
    }

    var categoryName by rememberSaveable { mutableStateOf(FeedbackCategory.Bug.name) }
    val category = FeedbackCategory.entries.firstOrNull { it.name == categoryName } ?: FeedbackCategory.Bug
    var message by rememberSaveable { mutableStateOf("") }
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.feedback_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        ExposedDropdownMenuBox(expanded = menuOpen, onExpandedChange = { menuOpen = it && !state.sending }) {
            OutlinedTextField(
                value = stringResource(category.labelRes),
                onValueChange = {},
                readOnly = true,
                singleLine = true,
                enabled = !state.sending,
                label = { Text(stringResource(R.string.feedback_category)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen) },
                colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            )
            ExposedDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                FeedbackCategory.entries.forEach { option ->
                    val isSelected = option == category
                    DropdownMenuItem(
                        text = { Text(stringResource(option.labelRes)) },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                )
                            }
                        } else {
                            null
                        },
                        contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                        modifier = Modifier.semantics { selected = isSelected },
                        onClick = {
                            categoryName = option.name
                            menuOpen = false
                        },
                    )
                }
            }
        }
        val emptyError = state.error == FeedbackError.EmptyMessage
        OutlinedTextField(
            value = message,
            onValueChange = {
                message = it.take(FeedbackRepository.MAX_MESSAGE)
                if (emptyError) onClearError()
            },
            label = { Text(stringResource(R.string.feedback_message)) },
            placeholder = { Text(stringResource(R.string.feedback_placeholder)) },
            isError = emptyError,
            supportingText = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (emptyError) {
                        Text(
                            stringResource(R.string.feedback_empty),
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Text(
                        stringResource(R.string.report_note_count, message.length, FeedbackRepository.MAX_MESSAGE),
                        textAlign = TextAlign.End,
                    )
                }
            },
            minLines = 4,
            maxLines = 8,
            enabled = !state.sending,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
        state.error?.takeIf { it != FeedbackError.EmptyMessage }?.let { error ->
            Text(
                stringResource(
                    when (error) {
                        FeedbackError.Network -> R.string.account_offline
                        FeedbackError.Failed -> R.string.feedback_failed
                        FeedbackError.EmptyMessage -> R.string.feedback_empty
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            Button(onClick = { onSend(category, message) }, enabled = !state.sending) {
                Text(stringResource(if (state.sending) R.string.report_sending else R.string.feedback_submit))
            }
        }
    }
}

@Composable
private fun Sent(onDone: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_check_circle_outlined),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )
        Text(
            stringResource(R.string.feedback_sent_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.feedback_sent_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onDone,
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Text(stringResource(R.string.done))
        }
    }
}

@BirdDexPreview
@Composable
private fun FeedbackSheetPreview() {
    BirdDexTheme {
        Surface {
            FeedbackSheetContent(
                state = FeedbackUiState(),
                onSend = { _, _ -> },
                onDismiss = {},
                onClearError = {},
            )
        }
    }
}
