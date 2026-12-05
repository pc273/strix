package dev.strix.feature.channels.components

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.strix.core.designsystem.image.rememberLogoRequest
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.NowNext
import dev.strix.feature.channels.R

/**
 * The side preview: logo slot (the floating player docks over it), then the programme on
 * now (time, title, synopsis) and what is next. The focused row already shows the channel
 * name, so the panel spends its height on the guide; long text ends with "…". Reports its
 * logo-slot bounds via [onSlotBounds] so the fullscreen scene knows where to morph from.
 */
@Composable
fun PreviewPanel(
    channel: Channel?,
    epg: NowNext?,
    onSlotBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    channel ?: return
    val current = epg?.current
    val context = LocalContext.current
    val timeFormat = remember(context) { DateFormat.getTimeFormat(context) }

    Column(
        modifier = modifier.background(StrixPalette.Surface, RoundedCornerShape(20.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp))
                    .onGloballyPositioned { onSlotBounds(it.boundsInRoot()) }
                    .background(StrixPalette.LogoPlaceholder)
                    .border(1.dp, StrixPalette.LogoBorder, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            val logo = channel.logoUrl
            if (logo != null) {
                AsyncImage(
                    model = rememberLogoRequest(logo),
                    contentDescription = channel.name,
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                )
            } else {
                Text(
                    text = channel.label.take(1).uppercase(),
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Keypad,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (current == null) {
            // Without guide data there is room for the name.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (channel.remoteNumber > 0) {
                    Text(
                        channel.remoteNumber.toString(),
                        color = StrixPalette.Primary,
                        fontSize = StrixTextSize.Caption,
                    )
                }
                Text(
                    channel.label,
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Secondary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(R.string.channels_no_programme),
                color = StrixPalette.Muted,
                fontSize = StrixTextSize.Caption,
            )
            Spacer(Modifier.weight(1f))
        } else {
            val start = timeFormat.format(current.startEpochSec * 1000)
            Text(
                text = "$start–${timeFormat.format(current.endEpochSec * 1000)}",
                color = StrixPalette.Muted,
                fontSize = StrixTextSize.Caption,
                maxLines = 1,
            )
            Text(
                text = current.title,
                color = StrixPalette.OnBackground,
                fontSize = StrixTextSize.Secondary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // The synopsis shows as many whole lines as the remaining height allows, then "…".
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val lineHeight = with(LocalDensity.current) { SYNOPSIS_LINE_HEIGHT.toDp() }
                val lines = (maxHeight / lineHeight).toInt()
                val synopsis = current.description
                if (lines > 0 && !synopsis.isNullOrBlank()) {
                    Text(
                        text = synopsis,
                        color = StrixPalette.Muted,
                        fontSize = StrixTextSize.Caption,
                        lineHeight = SYNOPSIS_LINE_HEIGHT,
                        maxLines = lines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        epg?.next?.let { next ->
            val upNext = "${timeFormat.format(next.startEpochSec * 1000)} ${next.title}"
            Text(
                text = stringResource(R.string.channels_up_next, upNext),
                color = StrixPalette.Muted,
                fontSize = StrixTextSize.Caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val SYNOPSIS_LINE_HEIGHT = 22.sp
