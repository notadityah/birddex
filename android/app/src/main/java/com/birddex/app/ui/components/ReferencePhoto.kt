package com.birddex.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.birddex.app.BuildConfig
import com.birddex.app.R
import com.birddex.app.data.birds.BirdImages
import com.birddex.app.ui.theme.BirdDexTheme

/**
 * A species' reference photo, loaded from the website (`<site>/birds/<slug>.jpg`) and cached
 * by Coil, with [BirdPlaceholder] while loading or if it can't load (the website's fallback).
 * Wherever it is shown, show [PhotoCreditText] too: the photos' licences require it.
 */
@Composable
fun ReferencePhoto(
    slug: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val request = remember(context, slug) {
        ImageRequest.Builder(context)
            .data(BirdImages.url(BuildConfig.BASE_URL, slug))
            .crossfade(true)
            .build()
    }
    var loaded by remember(slug) { mutableStateOf(false) }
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
            contentScale = ContentScale.Crop,
            onLoading = { loaded = false },
            onSuccess = { loaded = true },
            onError = { loaded = false },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * "Photo: JJ Harrison (CC BY-SA 3.0)" with the photographer linked to the photo's Wikimedia
 * Commons page (website: BirdStatsCard.vue and DetectPage.vue). Nothing if there's no credit.
 */
@Composable
fun PhotoCreditText(slug: String, modifier: Modifier = Modifier, textAlign: TextAlign? = null) {
    val credit = BirdImages.credit(slug) ?: return
    val full = stringResource(R.string.photo_credit, credit.author, credit.license)
    val linkColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hasLink = remember(full, credit) { full.indexOf(credit.author) >= 0 }
    val text = remember(full, credit, linkColor) {
        val start = full.indexOf(credit.author)
        buildAnnotatedString {
            if (start < 0) { // a translation that reworded the author away: show it unlinked
                append(full)
                return@buildAnnotatedString
            }
            append(full.substring(0, start))
            withLink(
                LinkAnnotation.Url(
                    credit.sourceUrl,
                    TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                ),
            ) { append(credit.author) }
            append(full.substring(start + credit.author.length))
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = textAlign,
        modifier = if (hasLink) {
            modifier
                .defaultMinSize(minHeight = 48.dp)
                .wrapContentHeight(Alignment.CenterVertically)
        } else {
            modifier
        },
    )
}

@BirdDexPreview
@Composable
private fun ReferencePhotoPreview() {
    BirdDexTheme {
        Surface {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReferencePhoto(
                    slug = PreviewFixtures.rainbowLorikeet.slug,
                    contentDescription = null,
                    modifier = Modifier.size(160.dp),
                )
                PhotoCreditText(
                    slug = PreviewFixtures.rainbowLorikeet.slug,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
