package dev.strix.feature.channels.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.designsystem.focus.StrixFocus
import dev.strix.core.designsystem.image.rememberLogoRequest
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.EpgProgramme

/**
 * One channel row: number, logo, name. Fixed height and a single content type (shared
 * with [ChannelRowSkeleton]) so the LazyColumn reuses slots and scrolling stays smooth.
 * Focus styling is the Surface's own (shared StrixFocus defaults), so moving focus does
 * not recompose rows at all.
 */
@Composable
fun ChannelRow(
    channel: Channel,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sourceCount: Int = 1,
    favourite: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    now: EpgProgramme? = null,
    clock: State<Long>? = null,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        scale = StrixFocus.rowScale(),
        colors = StrixFocus.rowColors(),
        border = StrixFocus.rowBorder(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        modifier =
            modifier
                .fillMaxWidth()
                .height(ChannelListDefaults.ROW_HEIGHT.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged {
                    if (it.isFocused) {
                        PerfMarks.mark("row_focus")
                        onFocused()
                    }
                },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
        ) {
            Text(
                text = if (channel.remoteNumber > 0) channel.remoteNumber.toString() else "—",
                color = StrixPalette.Muted,
                fontSize = StrixTextSize.Secondary,
                fontWeight = FontWeight.Medium,
                // Tabular digits keep numbers aligned in a column without a monospace font.
                style = TextStyle(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(48.dp),
            )
            ChannelLogo(channel)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = (if (favourite) "★ " else "") + channel.label,
                    color = StrixPalette.OnBackground,
                    fontSize = StrixTextSize.Body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (now != null) {
                    Text(
                        text = now.title,
                        color = StrixPalette.Muted,
                        fontSize = StrixTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (clock != null) RowProgress(now, clock)
                }
            }
            if (sourceCount > 1) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.semantics { contentDescription = "$sourceCount saved sources" },
                ) {
                    val ink = StrixPalette.Muted
                    Canvas(Modifier.size(16.dp)) {
                        val line = 1.4.dp.toPx()
                        val w = size.width; val h = size.height
                        drawLine(ink, Offset(w*.30f,h*.10f), Offset(w*.90f,h*.10f), line)
                        drawLine(ink, Offset(w*.90f,h*.10f), Offset(w*.90f,h*.70f), line)
                        drawRect(ink, Offset(w*.10f,h*.30f), Size(w*.60f,h*.60f), style = Stroke(line))
                    }
                    Text(sourceCount.toString(), color = ink, fontSize = StrixTextSize.Caption, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun ChannelLogo(channel: Channel) {
    Box(
        modifier =
            Modifier
                .size(ChannelListDefaults.LOGO_SIZE.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(StrixPalette.LogoScrim)
                .border(1.dp, StrixPalette.LogoBorder, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val logo = channel.logoUrl
        if (logo != null) {
            // Coil 3 decodes to the box constraints, so cached bitmaps stay small.
            AsyncImage(
                model = rememberLogoRequest(logo),
                contentDescription = channel.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(6.dp),
            )
        } else {
            Text(
                text = channel.label.take(1).uppercase(),
                color = StrixPalette.OnBackground,
                fontSize = StrixTextSize.Body,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Placeholder row shown while a page loads; same shape as [ChannelRow] for slot reuse. */
@Composable
fun ChannelRowSkeleton() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .height(ChannelListDefaults.ROW_HEIGHT.dp)
                .padding(horizontal = 14.dp),
    ) {
        Spacer(Modifier.width(44.dp))
        Box(
            Modifier
                .size(ChannelListDefaults.LOGO_SIZE.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(StrixPalette.LogoScrim),
        )
        Box(
            Modifier
                .width(160.dp)
                .height(14.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(StrixPalette.LogoScrim),
        )
    }
}

/** 3 dp programme progress; the shared minute tick is read while drawing, so rows only redraw. */
@Composable
private fun RowProgress(
    now: EpgProgramme,
    clock: State<Long>,
) {
    Box(
        Modifier
            .fillMaxWidth(PROGRESS_FRACTION)
            .height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(StrixPalette.Border)
            .drawBehind {
                val span = (now.endEpochSec - now.startEpochSec).coerceAtLeast(1)
                val fraction = ((clock.value - now.startEpochSec).toFloat() / span).coerceIn(0f, 1f)
                drawRect(StrixPalette.Primary, size = size.copy(width = size.width * fraction))
            },
    )
}

private const val PROGRESS_FRACTION = 0.6f
