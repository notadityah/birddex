package com.birddex.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.birddex.app.R
import com.birddex.app.ui.theme.BirdDexTheme

/**
 * A user's sighting photo. Cached under [imageKey] (the stable S3 key), not [imageUrl]: the
 * presigned URL changes on every API fetch and expires after an hour, so caching by URL would
 * re-download every time and show nothing offline. Falls back to [BirdPlaceholder].
 */
@Composable
fun SightingPhoto(
    imageKey: String,
    imageUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    /** Crop fills a tile (dex cards); Fit shows the whole photo (detail sheet). */
    contentScale: ContentScale = ContentScale.Crop,
) {
    val context = LocalPlatformContext.current
    val request = remember(context, imageUrl, imageKey) {
        ImageRequest.Builder(context)
            .data(imageUrl)
            .memoryCacheKey(imageKey)
            .diskCacheKey(imageKey)
            .crossfade(true)
            .build()
    }
    var loaded by remember(imageKey) { mutableStateOf(false) }
    val placeholderAlpha by animateFloatAsState(
        targetValue = if (loaded) 0f else 1f,
        label = "placeholderAlpha",
    )
    Box(modifier, contentAlignment = Alignment.Center) {
        if (placeholderAlpha > 0f) {
            BirdPlaceholder(Modifier.alpha(placeholderAlpha))
        }
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = contentScale,
            onLoading = { loaded = false },
            onSuccess = { loaded = true },
            onError = { loaded = false },
            modifier = if (contentScale == ContentScale.Fit) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
        )
    }
}

/** Faded origami bird on a grey tile, like the website's "not found yet" cards. */
@Composable
fun BirdPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_bird_origami),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth(0.4f)
                .alpha(0.3f),
        )
    }
}

@BirdDexPreview
@Composable
private fun BirdPlaceholderPreview() {
    BirdDexTheme {
        Surface {
            BirdPlaceholder(Modifier.size(160.dp))
        }
    }
}
