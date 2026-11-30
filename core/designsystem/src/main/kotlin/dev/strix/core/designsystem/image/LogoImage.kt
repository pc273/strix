package dev.strix.core.designsystem.image

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Size

/**
 * Channel logos are decoded once at one size and shared by the list row, preview panel,
 * programme banner and guide (one memory-cache entry per logo instead of one per slot).
 * Logos are flat artwork, so a single ~80 dp decode stays sharp in every slot.
 */
object ChannelLogos {
    const val DECODE_PX = 160

    fun request(
        context: Context,
        url: String,
    ): ImageRequest =
        ImageRequest
            .Builder(context)
            .data(url)
            .size(Size(DECODE_PX, DECODE_PX))
            .precision(Precision.INEXACT)
            .build()

    /** Warms the memory and disk caches; Coil drops requests already cached. */
    fun prefetch(
        context: Context,
        urls: Collection<String>,
    ) {
        val loader = SingletonImageLoader.get(context)
        for (url in urls) loader.enqueue(request(context, url))
    }
}

/** The shared logo request for [url], for `AsyncImage(model = …)`. */
@Composable
fun rememberLogoRequest(url: String): ImageRequest {
    val context = LocalContext.current
    return remember(url) { ChannelLogos.request(context, url) }
}
