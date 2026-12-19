package com.birddex.app.ui.detect

import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.birddex.app.R
import com.birddex.app.data.birds.Bird
import com.birddex.app.data.detect.Detection
import com.birddex.app.data.detect.Usage
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import com.birddex.app.data.detect.Prediction
import com.birddex.app.data.network.ApiError
import com.birddex.app.ui.components.BirdDexPreview
import com.birddex.app.ui.components.BirdStatsCard
import com.birddex.app.ui.components.ErrorBanner
import com.birddex.app.ui.components.PhotoCreditText
import com.birddex.app.ui.components.PreviewFixtures
import com.birddex.app.ui.components.ReferencePhoto
import com.birddex.app.ui.theme.BirdDexTheme
import java.io.File
import kotlinx.coroutines.launch

/**
 * Photo → bird detection (website: DetectPage.vue + ImageUploader.vue). The photo comes from
 * the system photo picker or the system camera app, so no permission is needed: the picker
 * grants access to just the chosen photo, and the camera app writes into a file we share
 * with it. (Declaring the CAMERA permission would make it required, so the app doesn't.)
 */
@Composable
fun DetectScreen(
    /** "View in MyDex" after saving a sighting. */
    onOpenDex: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DetectViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dex by viewModel.dex.collectAsStateWithLifecycle()
    val usage by viewModel.usage.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshUsage() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        viewModel.onPhotoPicked(uri?.toString())
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        viewModel.onCameraResult(saved)
    }

    DetectContent(
        state = state,
        dex = dex,
        usage = usage,
        hasCamera = hasCamera,
        onTakePhoto = {
            scope.launch {
                viewModel.prepareCamera()?.let { uri ->
                    try {
                        takePhoto.launch(uri.toUri())
                    } catch (_: ActivityNotFoundException) {
                        viewModel.onCameraUnavailable()
                    }
                }
            }
        },
        onChoosePhoto = {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onChangePhoto = viewModel::clearPhoto,
        onDetect = viewModel::detect,
        onSelectMatch = viewModel::selectMatch,
        onSave = viewModel::save,
        onReport = viewModel::openReport,
        onOpenDex = {
            viewModel.detectAnother() // the website's Detect page starts over when you come back
            onOpenDex()
        },
        onDetectAnother = viewModel::detectAnother,
        onSendReport = viewModel::sendReport,
        onCloseReport = viewModel::closeReport,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetectContent(
    state: DetectUiState,
    dex: DexProgress,
    hasCamera: Boolean,
    onTakePhoto: () -> Unit,
    onChoosePhoto: () -> Unit,
    onChangePhoto: () -> Unit,
    onDetect: () -> Unit,
    onSelectMatch: (String) -> Unit,
    onSave: (notes: String, shareToGallery: Boolean) -> Unit,
    onReport: () -> Unit,
    onOpenDex: () -> Unit,
    onDetectAnother: () -> Unit,
    onSendReport: (String) -> Unit,
    onCloseReport: () -> Unit,
    usage: Usage? = null,
    modifier: Modifier = Modifier,
) {
    val photo = state.photo
    val detection = state.detection
    val report = state.report
    if (photo != null && detection != null && report != null) {
        ReportMatchSheet(
            photo = photo,
            details = detectionReportDetails(state.selectedBird, detection.predictions),
            report = report,
            onSend = onSendReport,
            onDismiss = onCloseReport,
        )
    }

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
                        stringResource(R.string.tab_detect),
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
                .imePadding()
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .animateContentSize()
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = 16.dp + innerPadding.calculateBottomPadding(),
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(R.string.detect_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                usage?.let {
                    Column {
                        Text(
                            stringResource(R.string.usage_counts, it.detections.remaining, it.detections.limit, it.uploads.remaining),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            stringResource(R.string.usage_storage, it.bytes.used / 1048576.0, it.bytes.limit / 1048576),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (it.detectionPaused) Text(stringResource(R.string.usage_paused_detection))
                        if (it.uploadsPaused) Text(stringResource(R.string.usage_paused_upload))
                    }
                }

                val saved = state.saved
                if (saved != null) {
                    SightingSaved(
                        bird = saved,
                        dex = dex,
                        onOpenDex = onOpenDex,
                        onDetectAnother = onDetectAnother,
                    )
                } else if (photo == null) {
                    PhotoInput(
                        hasCamera = hasCamera,
                        importing = state.importing,
                        error = state.inputError,
                        onTakePhoto = onTakePhoto,
                        onChoosePhoto = onChoosePhoto,
                    )
                } else {
                    SelectedPhoto(
                        photo,
                        matchedBird = state.selectedBird,
                        // Hidden while saving, as on the website: half a save would leave a photo-less sighting.
                        onChangePhoto = onChangePhoto.takeUnless { state.saving },
                    )
                    DetectSection(
                        state,
                        dex = dex,
                        onDetect = onDetect,
                        onSelectMatch = onSelectMatch,
                        onSave = onSave,
                        onReport = onReport,
                    )
                }
            }
        }
    }
}

/** Under the photo (website: the Detect button, spinner, error banner and results). */
@Composable
private fun DetectSection(
    state: DetectUiState,
    dex: DexProgress,
    onDetect: () -> Unit,
    onSelectMatch: (String) -> Unit,
    onSave: (notes: String, shareToGallery: Boolean) -> Unit,
    onReport: () -> Unit,
) {
    val error = state.detectError
    val detection = state.detection
    when {
        state.detecting -> Detecting()
        error != null -> DetectFailed(error, onRetry = onDetect)
        detection != null -> {
            DetectionResults(detection, selectedSlug = state.selectedSlug, onSelect = onSelectMatch)
            // The reference photo is already beside the user's (website: show-photo="false").
            state.selectedBird?.let { bird ->
                BirdStatsCard(bird)
                SightingSaver(
                    bird = bird,
                    alreadyFound = bird.id in dex.foundBirdIds,
                    saving = state.saving,
                    error = state.saveError,
                    onSave = onSave,
                )
            }
            // Always offered: the model names one of its 36 species even when the bird is none
            // of them (website: "Wrong match? Report this bird").
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextButton(onClick = onReport) { Text(stringResource(R.string.report_link)) }
            }
        }
        else -> Button(onClick = onDetect, enabled = state.canDetect, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.detect_button))
        }
    }
}

@Composable
private fun Detecting() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.detecting), style = MaterialTheme.typography.bodyMedium)
        }
        // The server loads the model on its first request after a quiet spell (10–15 s).
        Text(
            stringResource(R.string.detecting_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DetectFailed(error: ApiError, onRetry: () -> Unit) {
    ErrorBanner(message = error.quotaMessage(R.string.detect_failed, detection = true), onRetry = onRetry)
}

@Composable
internal fun ApiError.quotaMessage(fallback: Int, detection: Boolean = false): String {
    if (this == ApiError.Network) return stringResource(R.string.detect_offline)
    if (this !is ApiError.Http) return stringResource(fallback)
    return when {
        reason == "paused" -> stringResource(if (detection) R.string.usage_paused_detection else R.string.usage_paused_upload)
        reason == "user_day" -> stringResource(R.string.usage_user_day)
        reason == "global_day" -> stringResource(R.string.usage_global_day)
        reason == "storage" -> stringResource(R.string.usage_storage_full)
        code == 413 -> stringResource(R.string.usage_too_large)
        code == 429 -> stringResource(R.string.usage_retry, retryAfter ?: 60)
        else -> stringResource(fallback)
    }
}

/** The website's ImageUploader: "Take photo" (when the phone has a camera) and "Choose photo". */
@Composable
private fun PhotoInput(
    hasCamera: Boolean,
    importing: Boolean,
    error: PhotoInputError?,
    onTakePhoto: () -> Unit,
    onChoosePhoto: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_bird_origami),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp),
            )
            if (hasCamera) {
                Button(
                    onClick = onTakePhoto,
                    enabled = !importing,
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ButtonIcon(R.drawable.ic_photo_camera_outlined)
                    Text(stringResource(R.string.take_photo))
                }
            }
            OutlinedButton(
                onClick = onChoosePhoto,
                enabled = !importing,
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                modifier = Modifier.fillMaxWidth(),
            ) {
                ButtonIcon(R.drawable.ic_photo_library_outlined)
                Text(stringResource(R.string.choose_photo))
            }
            if (importing) {
                val importingDescription = stringResource(R.string.a11y_importing_photo)
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(24.dp)
                        .semantics { contentDescription = importingDescription },
                )
            }
            error?.let {
                Text(
                    stringResource(it.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun ButtonIcon(iconRes: Int) {
    Icon(painterResource(iconRes), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
}

/**
 * The user's photo, whole; once a bird is matched, side by side with that bird's reference
 * photo instead, so a wrong match is obvious at a glance (website: DetectPage.vue).
 */
@Composable
private fun SelectedPhoto(photo: File, matchedBird: Bird?, onChangePhoto: (() -> Unit)?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (matchedBird == null) {
            AsyncImage(
                model = photo,
                contentDescription = stringResource(R.string.detect_selected_photo),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 384.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ComparedPhoto(caption = stringResource(R.string.your_photo), modifier = Modifier.weight(1f)) {
                    AsyncImage(
                        model = photo,
                        contentDescription = stringResource(R.string.detect_selected_photo),
                        contentScale = ContentScale.Crop,
                        modifier = it,
                    )
                }
                ComparedPhoto(
                    caption = stringResource(R.string.reference_caption, matchedBird.name),
                    credit = { PhotoCreditText(matchedBird.slug, textAlign = TextAlign.Center) },
                    modifier = Modifier.weight(1f),
                ) {
                    ReferencePhoto(
                        slug = matchedBird.slug,
                        contentDescription = stringResource(R.string.reference_photo_description, matchedBird.name),
                        modifier = it,
                    )
                }
            }
        }
        onChangePhoto?.let { TextButton(onClick = it) { Text(stringResource(R.string.change_photo)) } }
    }
}

@Composable
private fun ComparedPhoto(
    caption: String,
    modifier: Modifier = Modifier,
    credit: @Composable () -> Unit = {},
    image: @Composable (Modifier) -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        image(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Text(
            caption,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        credit()
    }
}

private fun PhotoInputError.messageRes(): Int = when (this) {
    PhotoInputError.NotAnImage -> R.string.detect_error_not_image
    PhotoInputError.TooLarge -> R.string.detect_error_too_large
    PhotoInputError.ImportFailed -> R.string.detect_error_import
    PhotoInputError.NoCameraApp -> R.string.detect_error_no_camera
    PhotoInputError.CameraFailed -> R.string.detect_error_camera
    PhotoInputError.Unreadable -> R.string.detect_error_unreadable
}

@BirdDexPreview
@Composable
private fun DetectInitialPreview() {
    BirdDexTheme {
        DetectContent(
            state = DetectUiState(),
            dex = DexProgress(),
            hasCamera = true,
            onTakePhoto = {},
            onChoosePhoto = {},
            onChangePhoto = {},
            onDetect = {},
            onSelectMatch = {},
            onSave = { _, _ -> },
            onReport = {},
            onOpenDex = {},
            onDetectAnother = {},
            onSendReport = {},
            onCloseReport = {},
        )
    }
}

@BirdDexPreview
@Composable
private fun DetectResultsPreview() {
    val lorikeet = PreviewFixtures.rainbowLorikeet
    val kookaburra = PreviewFixtures.laughingKookaburra
    val detection = Detection(
        predictions = listOf(
            Prediction(lorikeet.slug, 91.37),
            Prediction(kookaburra.slug, 4.2),
        ),
        bestMatch = lorikeet,
        birds = mapOf(
            lorikeet.slug to lorikeet,
            kookaburra.slug to kookaburra,
        ),
    )
    BirdDexTheme {
        DetectContent(
            state = DetectUiState(
                photo = File("preview.jpg"),
                detection = detection,
                selectedSlug = lorikeet.slug,
            ),
            dex = DexProgress(foundBirdIds = setOf(lorikeet.id), total = 36),
            hasCamera = true,
            onTakePhoto = {},
            onChoosePhoto = {},
            onChangePhoto = {},
            onDetect = {},
            onSelectMatch = {},
            onSave = { _, _ -> },
            onReport = {},
            onOpenDex = {},
            onDetectAnother = {},
            onSendReport = {},
            onCloseReport = {},
        )
    }
}
