package dev.strix.feature.channels.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.model.Channel

/**
 * One channel row: number, logo, name. Fixed height and a single content type (shared
 * with [ChannelRowSkeleton]) so the LazyColumn reuses slots and scrolling stays smooth.
 * The focus flag is local, so moving focus only recomposes the row that gained/lost it.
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
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = transparentSurfaceColors(),
        modifier =
            modifier
                .fillMaxWidth()
                .height(ChannelListDefaults.ROW_HEIGHT.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) {
                        PerfMarks.mark("row_focus")
                        onFocused()
                    }
                },
    ) {
        val rowShape = RoundedCornerShape(12.dp)
        val surface = if (focused) Modifier
            .background(StrixPalette.SurfaceVariant, rowShape)
            .border(2.dp, StrixPalette.Primary, rowShape) else Modifier
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = surface.fillMaxSize().padding(horizontal = 14.dp),
        ) {
            Text(
                text = if (channel.remoteNumber > 0) channel.remoteNumber.toString() else "—",
                color = if (focused) StrixPalette.Primary else StrixPalette.Muted,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                modifier = Modifier.width(44.dp),
            )
            ChannelLogo(channel)
            Text(
                text = (if (favourite) "★ " else "") + channel.label,
                color = StrixPalette.OnBackground,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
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
                    Text(sourceCount.toString(), color = ink, fontSize = 13.sp, maxLines = 1)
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
                model = logo,
                contentDescription = channel.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(6.dp),
            )
        } else {
            Text(
                text = channel.label.take(1).uppercase(),
                color = StrixPalette.OnBackground,
                fontSize = 18.sp,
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
