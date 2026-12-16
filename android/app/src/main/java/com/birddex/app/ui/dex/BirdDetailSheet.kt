package com.birddex.app.ui.dex

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.birddex.app.R
import com.birddex.app.data.sightings.Sighting
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.components.BirdStatsCard
import com.birddex.app.ui.components.PreviewFixtures
import com.birddex.app.ui.components.SightingPhoto
import com.birddex.app.ui.components.formatLongDate
import com.birddex.app.ui.theme.BirdDexTheme
import kotlinx.coroutines.launch

/** What the user can do with one of their sightings in the sheet. */
@Immutable
data class SightingActions(
    val busyIds: Set<String>,
    val onToggleShared: (Sighting) -> Unit,
    val onSavePhoto: (Sighting) -> Unit,
    val onDelete: (Sighting) -> Unit,
)

/**
 * Bird detail (website: BirdDetailModal.vue). Stats unlock once the bird is found, Pokédex
 * style; until then it points to Detect. Each sighting can be shared/unshared, saved to the
 * phone, or deleted (after confirmation).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BirdDetailSheet(
    entry: DexEntry,
    actions: SightingActions,
    onDismiss: () -> Unit,
    onFindBird: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
) {
    var confirmDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val confirmDelete = confirmDeleteId?.let { id -> entry.sightings.firstOrNull { it.id == id } }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var hidingForDetect by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        val snackbarClearance by animateDpAsState(
            targetValue = if (snackbarHostState?.currentSnackbarData != null) 72.dp else 0.dp,
            label = "sheetSnackbarClearance",
        )
        Box(Modifier.fillMaxWidth()) {
            BirdDetailSheetContent(
                entry = entry,
                actions = actions,
                onAskDelete = { confirmDeleteId = it.id },
                onFindBird = {
                    if (!hidingForDetect) {
                        hidingForDetect = true
                        scope.launch {
                            try {
                                sheetState.hide()
                            } finally {
                                hidingForDetect = false
                            }
                            if (!sheetState.isVisible) {
                                onFindBird()
                            }
                        }
                    }
                },
                extraBottomPadding = snackbarClearance,
            )
            if (snackbarHostState != null) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }

    confirmDelete?.let { sighting ->
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteId = null
                        actions.onDelete(sighting)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteId = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
internal fun BirdDetailSheetContent(
    entry: DexEntry,
    actions: SightingActions,
    onAskDelete: (Sighting) -> Unit,
    onFindBird: () -> Unit,
    modifier: Modifier = Modifier,
    extraBottomPadding: Dp = 0.dp,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 32.dp + extraBottomPadding),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.bird.name,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                entry.bird.scientificName,
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CountPill(entry)
        if (entry.found) {
            Found(entry, actions, onAskDelete = onAskDelete)
        } else {
            NotFoundYet(onFindBird)
        }
    }
}

@Composable
private fun CountPill(entry: DexEntry) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (entry.found) colors.primaryContainer else colors.surfaceVariant,
        contentColor = if (entry.found) colors.onPrimaryContainer else colors.onSurfaceVariant,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Text(
            if (entry.found) {
                pluralStringResource(R.plurals.detail_sighting_count, entry.sightingCount, entry.sightingCount)
            } else {
                stringResource(R.string.detail_not_found)
            },
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun Found(entry: DexEntry, actions: SightingActions, onAskDelete: (Sighting) -> Unit) {
    // The user's own newest photo, uncropped like on the website.
    entry.photo?.let { photo ->
        photo.imageKey?.let { imageKey ->
            SightingPhoto(
                imageKey = imageKey,
                imageUrl = photo.imageUrl,
                contentDescription = stringResource(R.string.detail_photo_description, entry.bird.name),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .clip(MaterialTheme.shapes.medium),
            )
        }
    }
    BirdStatsCard(entry.bird, showName = false)
    Text(
        stringResource(R.string.detail_your_sightings),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    entry.sightings.forEach { sighting ->
        SightingRow(
            sighting = sighting,
            busy = sighting.id in actions.busyIds,
            onToggleShared = { actions.onToggleShared(sighting) },
            onSavePhoto = { actions.onSavePhoto(sighting) },
            onDelete = { onAskDelete(sighting) },
        )
    }
}

@Composable
private fun SightingRow(
    sighting: Sighting,
    busy: Boolean,
    onToggleShared: () -> Unit,
    onSavePhoto: () -> Unit,
    onDelete: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    sighting.seenAt?.let { formatLongDate(it) } ?: stringResource(R.string.detail_unknown_date),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(if (sighting.isPublic) R.string.detail_shared else R.string.detail_private),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (sighting.isPublic) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                sighting.notes?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.End,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(18.dp),
                        strokeWidth = 2.dp,
                    )
                }
                // Globe like the website: filled when shared.
                IconButton(
                    onClick = onToggleShared,
                    enabled = !busy,
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = if (sighting.isPublic) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ),
                ) {
                    Icon(
                        painterResource(if (sighting.isPublic) R.drawable.ic_public else R.drawable.ic_public_off),
                        contentDescription = stringResource(
                            if (sighting.isPublic) R.string.unshare_from_gallery else R.string.share_to_gallery,
                        ),
                    )
                }
                if (sighting.imageKey != null) {
                    IconButton(onClick = onSavePhoto, enabled = !busy) {
                        Icon(
                            painterResource(R.drawable.ic_download),
                            contentDescription = stringResource(R.string.save_photo),
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    enabled = !busy,
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_delete_outlined),
                        contentDescription = stringResource(R.string.delete_sighting),
                    )
                }
            }
        }
    }
}

@Composable
private fun NotFoundYet(onFindBird: () -> Unit) {
    Text(
        stringResource(R.string.detail_no_sightings),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onFindBird, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.detail_go_detect))
    }
}

@BirdDexPreview
@Composable
private fun BirdDetailSheetFoundPreview() {
    val entry = DexEntry(
        bird = PreviewFixtures.rainbowLorikeet,
        sightings = listOf(
            PreviewFixtures.sampleSighting,
            PreviewFixtures.sighting(
                id = "sighting-2",
                detectedAt = "2026-10-04T06:30:00Z",
                createdAt = "2026-10-04T06:30:00Z",
                notes = null,
                isPublic = false,
            ),
        ),
    )
    BirdDexTheme {
        Surface {
            BirdDetailSheetContent(
                entry = entry,
                actions = SightingActions(
                    busyIds = emptySet(),
                    onToggleShared = {},
                    onSavePhoto = {},
                    onDelete = {},
                ),
                onAskDelete = {},
                onFindBird = {},
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

@BirdDexPreview
@Composable
private fun BirdDetailSheetNotFoundPreview() {
    BirdDexTheme {
        Surface {
            BirdDetailSheetContent(
                entry = DexEntry(bird = PreviewFixtures.superbFairyWren, sightings = emptyList()),
                actions = SightingActions(
                    busyIds = emptySet(),
                    onToggleShared = {},
                    onSavePhoto = {},
                    onDelete = {},
                ),
                onAskDelete = {},
                onFindBird = {},
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}
