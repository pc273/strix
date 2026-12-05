package dev.strix.feature.channels.playback

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.strix.core.designsystem.image.rememberLogoRequest
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixSpacing
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.NowNext
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.feature.channels.R

/**
 * Fullscreen programme banner: number badge, logo, name, the current programme with its
 * times and progress, what is next, and the clock, on a solid bar at the bottom. Values
 * are computed when the banner appears (it auto-hides after a few seconds), so nothing
 * ticks over the video. Visibility and auto-hide are owned by [FullscreenPlayerScene].
 */
@Composable
fun PlayerOverlay(
    channel: Channel,
    epg: NowNext?,
    modifier: Modifier = Modifier,
    source: StreamPlaybackController.CurrentSource? = null,
) {
    val nowSec = remember(channel.id, epg) { System.currentTimeMillis() / 1000 }
    // Follows the TV's 12/24-hour setting, like the guide.
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(StrixPalette.ScrimBar)
                .padding(horizontal = StrixSpacing.SafeHorizontal, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        if (channel.remoteNumber > 0) {
            Text(
                text = channel.remoteNumber.toString(),
                color = StrixPalette.OnPrimary,
                fontSize = StrixTextSize.Body,
                fontWeight = FontWeight.Bold,
                modifier =
                    Modifier
                        .background(StrixPalette.Primary, RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Box(
            modifier =
                Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StrixPalette.LogoPlaceholder),
            contentAlignment = Alignment.Center,
        ) {
            val logo = channel.logoUrl
            if (logo != null) {
                AsyncImage(
                    model = rememberLogoRequest(logo),
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                )
            } else {
                Text(
                    channel.label.take(1).uppercase(),
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Title,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = channel.label,
                color = StrixPalette.OnBackground,
                fontSize = StrixTextSize.Title,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            epg?.current?.let { now ->
                val start = timeFormat.format(now.startEpochSec * 1000)
                val times = "$start–${timeFormat.format(now.endEpochSec * 1000)}"
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = times,
                        color = StrixPalette.Muted,
                        fontSize = StrixTextSize.Secondary,
                        maxLines = 1,
                    )
                    Text(
                        now.title,
                        color = StrixPalette.OnBackground,
                        fontSize = StrixTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ProgrammeProgress(now.startEpochSec, now.endEpochSec, nowSec, Modifier.width(PROGRESS_WIDTH.dp))
            }
            source?.let { SourceLine(it) }
            epg?.next?.let {
                val next = "${timeFormat.format(it.startEpochSec * 1000)} ${it.title}"
                Text(
                    text = stringResource(R.string.channels_up_next, next),
                    color = StrixPalette.Muted,
                    fontSize = StrixTextSize.Caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = timeFormat.format(nowSec * 1000),
            color = StrixPalette.OnBackground,
            fontSize = StrixTextSize.Body,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.Top),
        )
    }
}

/** "Source 2 of 3 · IPTV · cdn.example.com"; the total appears once backups have been looked up. */
@Composable
private fun SourceLine(source: StreamPlaybackController.CurrentSource) {
    val position =
        source.total?.let { stringResource(R.string.channels_source_of, source.number, it) }
            ?: stringResource(R.string.channels_source, source.number)
    Text(
        text = listOfNotNull(position, source.title).joinToString(" · "),
        color = StrixPalette.Muted,
        fontSize = StrixTextSize.Caption,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A 3 dp progress track; drawn once, no animation. */
@Composable
internal fun ProgrammeProgress(
    startSec: Long,
    endSec: Long,
    nowSec: Long,
    modifier: Modifier = Modifier,
) {
    val fraction = if (endSec > startSec) ((nowSec - startSec).toFloat() / (endSec - startSec)).coerceIn(0f, 1f) else 0f
    Box(
        modifier
            .height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(StrixPalette.Border)
            .drawBehind { drawRect(StrixPalette.Primary, size = size.copy(width = size.width * fraction)) },
    )
}

private const val PROGRESS_WIDTH = 360

/** Full-screen container that places [PlayerOverlay] at the bottom (used by the scene). */
@Composable
fun PlayerOverlayContainer(
    channel: Channel,
    epg: NowNext?,
    source: StreamPlaybackController.CurrentSource? = null,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        PlayerOverlay(
            channel = channel,
            epg = epg,
            source = source,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
