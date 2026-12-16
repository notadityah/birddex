package com.birddex.app.ui.dex

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.birddex.app.R
import com.birddex.app.data.sightings.Sighting
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.components.BirdPlaceholder
import com.birddex.app.ui.components.ErrorBanner
import com.birddex.app.ui.components.LocalSnackbarHostState
import com.birddex.app.ui.components.PreviewFixtures
import com.birddex.app.ui.components.SightingPhoto
import com.birddex.app.ui.theme.BirdDexTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MyDex (website: MyDexPage.vue + BirdCard.vue): every species as a card, found ones with the
 * user's newest photo, plus progress and All / Found / Not Found filters. Tapping a card opens
 * the bird detail sheet.
 */
@Composable
fun DexScreen(
    /** "Go to Detect to find this bird" in the detail sheet. */
    onFindBird: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DexViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The open detail sheet, by bird id so it survives rotation and refreshes.
    var openBirdId by rememberSaveable { mutableStateOf<Int?>(null) }
    val openEntry = remember(state.entries, openBirdId) {
        openBirdId?.let { id -> state.entries.firstOrNull { it.bird.id == id } }
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainSnackbarHostState = LocalSnackbarHostState.current
    val sheetSnackbarHostState = remember { SnackbarHostState() }
    val latestSheetOpen by rememberUpdatedState(openEntry != null)
    val scope = rememberCoroutineScope()

    LaunchedEffect(openEntry != null) {
        if (openEntry == null) {
            sheetSnackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    // Short messages from share, photo save, and delete. Routed to the sheet's own snackbar host
    // while the modal sheet is open so messages remain visible above it.
    LaunchedEffect(viewModel, lifecycleOwner, resources, mainSnackbarHostState, sheetSnackbarHostState) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            withContext(Dispatchers.Main.immediate) {
                viewModel.messages.collect { message ->
                    val text = resources.getString(
                        when (message) {
                            DexMessage.ShareFailed -> R.string.share_failed
                            DexMessage.Deleted -> R.string.sighting_deleted
                            DexMessage.DeleteFailed -> R.string.delete_failed
                            DexMessage.PhotoSaved -> R.string.photo_saved
                            DexMessage.PhotoSaveFailed -> R.string.photo_save_failed
                        },
                    )
                    val host = if (latestSheetOpen) sheetSnackbarHostState else mainSnackbarHostState
                    if (host != null) {
                        launch {
                            host.currentSnackbarData?.dismiss()
                            host.showSnackbar(text)
                        }
                    }
                }
            }
        }
    }

    // Android 8–9 storage permission request before saving a photo; id is saved across rotation.
    var pendingSaveSightingId by rememberSaveable { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val sightingId = pendingSaveSightingId
        pendingSaveSightingId = null
        if (granted && sightingId != null) {
            viewModel.savePhotoById(sightingId)
        } else if (!granted) {
            scope.launch {
                val host = if (latestSheetOpen) sheetSnackbarHostState else mainSnackbarHostState
                if (host != null) {
                    host.currentSnackbarData?.dismiss()
                    host.showSnackbar(resources.getString(R.string.storage_permission_needed))
                }
            }
        }
    }

    val onSavePhoto: (Sighting) -> Unit = remember(context, viewModel, permissionLauncher) {
        { sighting ->
            val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED
            if (needsPermission) {
                pendingSaveSightingId = sighting.id
                permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                viewModel.savePhoto(sighting)
            }
        }
    }

    openEntry?.let { entry ->
        val actions = remember(state.busySightingIds, onSavePhoto, viewModel) {
            SightingActions(
                busyIds = state.busySightingIds,
                onToggleShared = viewModel::toggleShared,
                onSavePhoto = onSavePhoto,
                onDelete = viewModel::delete,
            )
        }
        BirdDetailSheet(
            entry = entry,
            actions = actions,
            onDismiss = { openBirdId = null },
            onFindBird = {
                openBirdId = null
                onFindBird()
            },
            snackbarHostState = sheetSnackbarHostState,
        )
    }

    DexContent(
        state = state,
        onRefresh = viewModel::refresh,
        onFilter = viewModel::setFilter,
        onOpenBird = { openBirdId = it },
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DexContent(
    state: DexUiState,
    onRefresh: () -> Unit,
    onFilter: (DexFilter) -> Unit,
    onOpenBird: (birdId: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val systemAndCutout = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val topAndHorizontalInsets = systemAndCutout.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
    )
    val contentInsets = systemAndCutout.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
    )
    val layoutDirection = LocalLayoutDirection.current

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.dex_title),
                        modifier = Modifier.semantics { heading() },
                    )
                },
                windowInsets = topAndHorizontalInsets,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = contentInsets,
    ) { innerPadding ->
        val topAndSidePadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            start = innerPadding.calculateStartPadding(layoutDirection),
            end = innerPadding.calculateEndPadding(layoutDirection),
        )
        val bottomInset = innerPadding.calculateBottomPadding()
        Box(
            Modifier
                .fillMaxSize()
                .padding(topAndSidePadding)
                .consumeWindowInsets(topAndSidePadding),
        ) {
            when {
                !state.cacheLoaded -> Unit
                state.entries.isEmpty() && state.refreshError != null ->
                    LoadFailed(
                        onRetry = onRefresh,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = bottomInset),
                    )
                state.entries.isEmpty() -> {
                    val loadingLabel = stringResource(R.string.a11y_loading_birds)
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(bottom = bottomInset)
                            .semantics { contentDescription = loadingLabel },
                    )
                }
                else -> PullToRefreshBox(
                    isRefreshing = state.refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    DexGrid(
                        state = state,
                        bottomPadding = bottomInset,
                        onFilter = onFilter,
                        onRetry = onRefresh,
                        onOpenBird = onOpenBird,
                    )
                }
            }
        }
    }
}

@Composable
private fun DexGrid(
    state: DexUiState,
    bottomPadding: Dp,
    onFilter: (DexFilter) -> Unit,
    onRetry: () -> Unit,
    onOpenBird: (birdId: Int) -> Unit,
) {
    LazyVerticalGrid(
        // Two columns on phones, more on wider screens (website: 2 → 5 columns).
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = 16.dp,
            end = 16.dp,
            bottom = 16.dp + bottomPadding,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        fullWidth(key = "header") { Header(state) }
        if (state.refreshError != null) {
            fullWidth(key = "refresh_error") {
                ErrorBanner(
                    message = stringResource(R.string.dex_showing_saved),
                    onRetry = onRetry,
                )
            }
        }
        fullWidth(key = "filters") { Filters(state.filter, onFilter) }
        val visible = state.visibleEntries
        if (visible.isEmpty()) {
            fullWidth(key = "empty") { NothingToShow() }
        } else {
            items(
                items = visible,
                key = { it.bird.id },
                contentType = { "bird" },
            ) { entry ->
                BirdCard(entry, onClick = { onOpenBird(entry.bird.id) })
            }
        }
    }
}

private fun LazyGridScope.fullWidth(
    key: Any,
    contentType: Any = key,
    content: @Composable () -> Unit,
) = item(key = key, contentType = contentType, span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun Header(state: DexUiState) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.userName?.let {
            Text(
                stringResource(R.string.dex_welcome, it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            pluralStringResource(R.plurals.dex_found_count, state.totalCount, state.foundCount, state.totalCount),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LinearProgressIndicator(
                progress = { if (state.totalCount == 0) 0f else state.foundCount.toFloat() / state.totalCount },
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {},
            )
            Text(
                stringResource(R.string.dex_percent_complete, state.percent),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun Filters(selected: DexFilter, onFilter: (DexFilter) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DexFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            FilterChip(
                selected = isSelected,
                onClick = { onFilter(filter) },
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
                label = {
                    Text(
                        stringResource(
                            when (filter) {
                                DexFilter.All -> R.string.dex_filter_all
                                DexFilter.Found -> R.string.dex_filter_found
                                DexFilter.NotFound -> R.string.dex_filter_not_found
                            },
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun BirdCard(entry: DexEntry, onClick: () -> Unit) {
    // A clickable card is read as one item by screen readers ("King Parrot, Found, …").
    Card(onClick = onClick) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            val photo = entry.photo
            if (entry.found && photo?.imageKey != null) {
                SightingPhoto(
                    imageKey = photo.imageKey,
                    imageUrl = photo.imageUrl,
                    contentDescription = null, // the name below describes the card
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BirdPlaceholder()
            }
            if (entry.found) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                ) {
                    Text(
                        stringResource(R.string.dex_found_badge),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.bird.name,
                style = MaterialTheme.typography.titleSmall,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                entry.bird.scientificName,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun NothingToShow() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.dex_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.dex_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LoadFailed(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.dex_load_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@BirdDexPreview
@Composable
private fun DexContentPreview() {
    val entries = listOf(
        DexEntry(PreviewFixtures.rainbowLorikeet, listOf(PreviewFixtures.sampleSighting)),
        DexEntry(PreviewFixtures.laughingKookaburra, emptyList()),
        DexEntry(PreviewFixtures.superbFairyWren, emptyList()),
    )
    BirdDexTheme {
        DexContent(
            state = DexUiState(
                entries = entries,
                filter = DexFilter.All,
                userName = "Jane",
                cacheLoaded = true,
            ),
            onRefresh = {},
            onFilter = {},
            onOpenBird = {},
        )
    }
}
