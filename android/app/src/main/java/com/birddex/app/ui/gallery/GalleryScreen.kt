package com.birddex.app.ui.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import com.birddex.app.R
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.gallery.GallerySighting
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.components.BirdPlaceholder
import com.birddex.app.ui.components.ErrorBanner
import com.birddex.app.ui.components.PreviewFixtures
import com.birddex.app.ui.components.RelativeDate
import com.birddex.app.ui.components.SightingPhoto
import com.birddex.app.ui.components.relativeDate
import com.birddex.app.ui.theme.BirdDexTheme
import java.time.Instant

/**
 * Community Gallery (website: GalleryPage.vue): every shared sighting, newest first, as photo
 * cards with the bird, who shared it and when. More load as you scroll, where the website has
 * a "Load More" button. A species filter narrows the feed, and tapping a card opens it
 * full-screen. Needs a connection; nothing is saved for offline use.
 */
@Composable
fun GalleryScreen(
    modifier: Modifier = Modifier,
    viewModel: GalleryViewModel = hiltViewModel(),
) {
    val items = viewModel.feed.collectAsLazyPagingItems()
    val refresh = items.loadState.refresh
    val now = remember(items.itemCount, refresh) { Instant.now() }
    val birdFilter by viewModel.birdFilter.collectAsStateWithLifecycle()
    val birds by viewModel.birdOptions.collectAsStateWithLifecycle()
    val openSighting by viewModel.openSighting.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()

    // A new filter is a new list: start it from the top. Skipped on first composition, so
    // coming back to the tab keeps the scroll position.
    var shownFilter by rememberSaveable { mutableStateOf(birdFilter) }
    LaunchedEffect(birdFilter) {
        if (birdFilter != shownFilter) {
            shownFilter = birdFilter
            gridState.scrollToItem(0)
        }
    }

    openSighting?.let { GallerySightingDetail(it, onClose = viewModel::close) }

    GalleryContent(
        birds = birds,
        birdFilter = birdFilter,
        onSelectBird = viewModel::setBirdFilter,
        isRefreshing = refresh is LoadState.Loading && items.itemCount > 0,
        onRefresh = items::refresh,
        refreshState = refresh,
        appendState = items.loadState.append,
        onRetry = items::retry,
        itemCount = items.itemCount,
        itemKey = items.itemKey { it.id },
        itemContentType = items.itemContentType { "sighting" },
        itemAt = { items[it] },
        now = now,
        onOpenSighting = viewModel::open,
        gridState = gridState,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GalleryContent(
    birds: List<Bird>,
    birdFilter: Int?,
    onSelectBird: (Int?) -> Unit,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    refreshState: LoadState,
    appendState: LoadState,
    onRetry: () -> Unit,
    itemCount: Int,
    itemKey: ((index: Int) -> Any)?,
    itemContentType: (index: Int) -> Any?,
    itemAt: (index: Int) -> GallerySighting?,
    now: Instant,
    onOpenSighting: (GallerySighting) -> Unit,
    modifier: Modifier = Modifier,
    gridState: LazyGridState = rememberLazyGridState(),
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
                        stringResource(R.string.gallery_title),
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
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(topAndSidePadding)
                .consumeWindowInsets(topAndSidePadding),
        ) {
            LazyVerticalGrid(
                // Two columns on phones, more on wider screens (website: 2 → 5 columns).
                columns = GridCells.Adaptive(minSize = 160.dp),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = 16.dp + innerPadding.calculateBottomPadding(),
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
            ) {
                fullWidth(key = "gallery:header") { Header() }
                fullWidth(key = "gallery:filter") {
                    BirdFilter(birds, selected = birdFilter, onSelect = onSelectBird)
                }
                when {
                    refreshState is LoadState.Error && itemCount == 0 ->
                        fullWidth(key = "gallery:load_error") { LoadFailed(onRetry = onRetry) }
                    refreshState is LoadState.Error ->
                        fullWidth(key = "gallery:refresh_error") {
                            ErrorBanner(
                                message = stringResource(R.string.gallery_refresh_failed),
                                onRetry = onRetry,
                            )
                        }
                    refreshState is LoadState.Loading && itemCount == 0 ->
                        fullWidth(key = "gallery:loading") { Loading(Modifier.padding(vertical = 48.dp)) }
                    refreshState is LoadState.NotLoading && itemCount == 0 ->
                        fullWidth(key = "gallery:empty") {
                            Empty(filteredTo = birds.firstOrNull { it.id == birdFilter })
                        }
                }
                items(count = itemCount, key = itemKey, contentType = itemContentType) { index ->
                    itemAt(index)?.let { sighting ->
                        GalleryCard(sighting, now, onClick = { onOpenSighting(sighting) })
                    }
                }
                appendState(appendState, onRetry = onRetry)
            }
        }
    }
}

private fun LazyGridScope.fullWidth(
    key: Any,
    contentType: Any = key,
    content: @Composable () -> Unit,
) = item(key = key, contentType = contentType, span = { GridItemSpan(maxLineSpan) }) { content() }

private fun LazyGridScope.appendState(append: LoadState, onRetry: () -> Unit) {
    when (append) {
        is LoadState.Loading -> fullWidth(key = "gallery:append_loading") { Loading(Modifier.padding(vertical = 16.dp)) }
        is LoadState.Error -> fullWidth(key = "gallery:append_error") {
            Problem(R.string.gallery_load_more_failed, onRetry = onRetry)
        }
        is LoadState.NotLoading -> Unit
    }
}

@Composable
private fun Header() {
    Text(
        stringResource(R.string.gallery_subtitle),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

/**
 * "All birds" or one species (website: the "Filter by bird" select). The menu lists the birds
 * the app has saved, so it works as soon as the Dex has loaded once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BirdFilter(birds: List<Bird>, selected: Int?, onSelect: (Int?) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val allBirds = stringResource(R.string.gallery_all_birds)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = birds.firstOrNull { it.id == selected }?.name ?: allBirds,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(stringResource(R.string.gallery_filter_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            BirdFilterOption(
                label = allBirds,
                isSelected = selected == null,
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            birds.forEach { bird ->
                BirdFilterOption(
                    label = bird.name,
                    isSelected = selected == bird.id,
                    onClick = {
                        onSelect(bird.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BirdFilterOption(label: String, isSelected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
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
        onClick = onClick,
    )
}

/** One shared sighting (website: GallerySightingCard.vue); tapping it opens the full view. */
@Composable
private fun GalleryCard(sighting: GallerySighting, now: Instant, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            if (sighting.imageUrl != null) {
                SightingPhoto(
                    imageKey = sighting.photoCacheKey,
                    imageUrl = sighting.imageUrl,
                    contentDescription = null, // the name below describes the card
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BirdPlaceholder()
            }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                sighting.birdName,
                style = MaterialTheme.typography.titleSmall,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.gallery_by, sighting.userName ?: stringResource(R.string.gallery_anonymous)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            sighting.sharedAt?.let { sharedAt ->
                val relative = relativeDate(sharedAt, now)
                val spoken = spokenRelativeDate(relative)
                Text(
                    relativeDateText(relative),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
                )
            }
        }
    }
}

@Composable
private fun relativeDateText(date: RelativeDate): String = when (date) {
    RelativeDate.Today -> stringResource(R.string.date_today)
    RelativeDate.Yesterday -> stringResource(R.string.date_yesterday)
    is RelativeDate.DaysAgo -> pluralStringResource(R.plurals.date_days_ago, date.days.toInt(), date.days)
    is RelativeDate.WeeksAgo -> stringResource(R.string.date_weeks_ago, date.weeks)
    is RelativeDate.MonthsAgo -> stringResource(R.string.date_months_ago, date.months)
    is RelativeDate.YearsAgo -> stringResource(R.string.date_years_ago, date.years)
}

@Composable
private fun spokenRelativeDate(date: RelativeDate): String = when (date) {
    RelativeDate.Today -> stringResource(R.string.date_today)
    RelativeDate.Yesterday -> stringResource(R.string.date_yesterday)
    is RelativeDate.DaysAgo -> pluralStringResource(R.plurals.time_ago_days_a11y, date.days.toInt(), date.days)
    is RelativeDate.WeeksAgo -> pluralStringResource(R.plurals.time_ago_weeks_a11y, date.weeks.toInt(), date.weeks)
    is RelativeDate.MonthsAgo -> pluralStringResource(R.plurals.time_ago_months_a11y, date.months.toInt(), date.months)
    is RelativeDate.YearsAgo -> pluralStringResource(R.plurals.time_ago_years_a11y, date.years.toInt(), date.years)
}

@Composable
private fun Loading(modifier: Modifier = Modifier) {
    val loadingLabel = stringResource(R.string.a11y_loading_gallery)
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(32.dp)
                .semantics { contentDescription = loadingLabel },
        )
    }
}

@Composable
private fun Empty(filteredTo: Bird?) {
    Text(
        if (filteredTo == null) {
            stringResource(R.string.gallery_empty)
        } else {
            stringResource(R.string.gallery_empty_filtered, filteredTo.name)
        },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
    )
}

@Composable
private fun LoadFailed(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp, horizontal = 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.gallery_load_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun Problem(@StringRes message: Int, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

@BirdDexPreview
@Composable
private fun GalleryContentPreview() {
    val sampleSightings = listOf(
        PreviewFixtures.sampleGallerySighting,
        PreviewFixtures.gallerySighting(
            id = "gallery-2",
            bird = PreviewFixtures.laughingKookaburra,
            createdAt = "2026-11-04T03:12:45Z",
            detectedAt = "2026-11-04T03:12:45Z",
            userName = null,
        ),
        PreviewFixtures.gallerySighting(
            id = "gallery-3",
            bird = PreviewFixtures.superbFairyWren,
            createdAt = "2026-11-19T03:12:45Z",
            detectedAt = "2026-11-19T03:12:45Z",
            userName = "Alex",
        ),
    )
    BirdDexTheme {
        GalleryContent(
            birds = PreviewFixtures.sampleBirds,
            birdFilter = null,
            onSelectBird = {},
            isRefreshing = false,
            onRefresh = {},
            refreshState = LoadState.NotLoading(endOfPaginationReached = true),
            appendState = LoadState.NotLoading(endOfPaginationReached = true),
            onRetry = {},
            itemCount = sampleSightings.size,
            itemKey = { sampleSightings[it].id },
            itemContentType = { "sighting" },
            itemAt = { sampleSightings[it] },
            now = Instant.parse("2026-11-20T03:12:45Z"),
            onOpenSighting = {},
        )
    }
}
