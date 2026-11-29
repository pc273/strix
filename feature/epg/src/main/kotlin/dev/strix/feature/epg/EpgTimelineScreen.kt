package dev.strix.feature.epg

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import androidx.tv.material3.Text
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.EpgProgramme
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Program guide: channels down, clock across. Channels page in via the keyset source;
 * each row loads its programmes for the shared window and positions them proportionally
 * on the time axis. A primary-coloured line marks "now". OK tunes the focused channel; Back exits.
 */
@Composable
fun EpgTimelineScreen(
    viewModel: EpgTimelineViewModel,
    onBack: () -> Unit,
    onTuneChannel: (Channel) -> Unit,
    modifier: Modifier = Modifier,
    playingChannel: Channel? = null,
) {
    val channels = viewModel.channels.collectAsLazyPagingItems()
    val listState = rememberLazyListState()
    val firstRowFocus = remember { FocusRequester() }
    val clock = viewModel.clock.collectAsStateWithLifecycle(initialValue = System.currentTimeMillis() / 1000)
    val window by remember(clock) { derivedStateOf(structuralEqualityPolicy()) { EpgTimelineWindow.at(clock.value) } }

    // Open on the playing channel: its catalogue number is its row in this list.
    val playingIndex = remember(playingChannel) { playingChannel?.channelNumber?.takeIf { it > 0 }?.minus(1) }
    val playingFocus = remember { FocusRequester() }
    var landed by remember { mutableStateOf(false) }
    LaunchedEffect(channels.itemCount) {
        if (landed || channels.itemCount == 0) return@LaunchedEffect
        landed = true
        val focused =
            playingIndex != null &&
                focusPlaying(channels, listState, playingIndex, playingChannel, playingFocus)
        if (focused || runCatching { firstRowFocus.requestFocus() }.getOrDefault(false)) PerfMarks.mark("guide_focus")
    }

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(StrixPalette.BackgroundElevated, StrixPalette.Background)))
                .padding(horizontal = 40.dp, vertical = 28.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Back) {
                        onBack()
                        true
                    } else {
                        false
                    }
                },
    ) {
        Text(
            text = stringResource(R.string.epg_title),
            color = StrixPalette.OnBackground,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
        )

        Row(modifier = Modifier.fillMaxWidth().padding(top = 18.dp)) {
            Spacer(Modifier.width(LABEL_WIDTH.dp))
            TimeAxis(startSec = window.startSec, durationSec = window.durationSec, modifier = Modifier.weight(1f))
        }

        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(ROW_SPACING.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(
                count = channels.itemCount,
                key = channels.itemKey { it.id.value },
                contentType = { "epg" },
            ) { index ->
                val channel = channels[index]
                if (channel == null) {
                    EpgRowSkeleton()
                } else {
                    val rowWindow = window
                    val programmes by produceState(
                        initialValue = emptyList<EpgProgramme>(),
                        key1 = channel.id.value,
                        key2 = rowWindow,
                    ) {
                        value = viewModel.timeline(channel, rowWindow)
                    }
                    EpgRow(
                        channel = channel,
                        programmes = programmes,
                        window = rowWindow,
                        clock = clock,
                        focusRequester =
                            when {
                                index == playingIndex && channel.id == playingChannel?.id -> playingFocus
                                index == 0 -> firstRowFocus
                                else -> null
                            },
                        onTune = { onTuneChannel(channel) },
                    )
                }
            }
        }
    }
}

/** Scrolls the playing channel's row to the middle and focuses it; false if it is not there. */
private suspend fun focusPlaying(
    channels: LazyPagingItems<Channel>,
    listState: LazyListState,
    index: Int,
    playing: Channel?,
    focus: FocusRequester,
): Boolean =
    withTimeoutOrNull(LANDING_TIMEOUT_MS) {
        if (index >= channels.itemCount) return@withTimeoutOrNull false
        listState.scrollToItem(index)
        snapshotFlow { channels.peek(index)?.id }.first { it != null }
        if (channels.peek(index)?.id != playing?.id) return@withTimeoutOrNull false
        val viewport = listState.layoutInfo.viewportSize.height
        val row =
            listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == index }
                ?.size ?: 0
        listState.scrollToItem(index, -((viewport - row).coerceAtLeast(0) / 2))
        var focused = false
        repeat(FOCUS_FRAMES) {
            if (!focused) {
                withFrameNanos { }
                focused = runCatching { focus.requestFocus() }.getOrDefault(false)
            }
        }
        focused
    } == true

@Composable
private fun TimeAxis(
    startSec: Long,
    durationSec: Long,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(24.dp)) {
        val widthPx = constraints.maxWidth.toFloat()
        // One label per elapsed hour across the window (skip the far edge).
        var tick = startSec
        while (tick < startSec + durationSec) {
            val fraction = (tick - startSec).toFloat() / durationSec
            val xPx = fraction * widthPx
            Text(
                text = formatHour(tick),
                color = StrixPalette.Muted,
                fontSize = 12.sp,
                modifier = Modifier.offset { IntOffset(xPx.roundToInt(), 0) },
            )
            tick += SECONDS_PER_HOUR
        }
    }
}

@Composable
private fun EpgRow(
    channel: Channel,
    programmes: List<EpgProgramme>,
    window: EpgTimelineWindow,
    clock: State<Long>,
    focusRequester: FocusRequester?,
    onTune: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .height(ROW_HEIGHT.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clickable(role = Role.Button, onClick = onTune)
                .then(
                    if (focused) {
                        Modifier.background(StrixPalette.Surface, rowShape).border(2.dp, StrixPalette.Primary, rowShape)
                    } else {
                        Modifier
                    },
                ),
    ) {
        Column(modifier = Modifier.width(LABEL_WIDTH.dp).padding(horizontal = 12.dp)) {
            Text(
                text = channel.remoteNumber.takeIf { it > 0 }?.toString() ?: "—",
                color = if (focused) StrixPalette.Primary else StrixPalette.Muted,
                fontSize = 12.sp,
                maxLines = 1,
            )
            Text(
                channel.label,
                color = StrixPalette.OnBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
            )
        }

        BoxWithConstraints(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp)
                    .then(if (programmes.isNotEmpty()) Modifier.drawNowMarker(window, clock) else Modifier),
        ) {
            val widthPx = constraints.maxWidth.toFloat()
            val density = LocalDensity.current
            if (programmes.isEmpty()) {
                Text(
                    text = stringResource(R.string.epg_no_guide),
                    color = StrixPalette.Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
                )
            } else {
                val startSec = window.startSec
                val durationSec = window.durationSec
                programmes.forEach { programme ->
                    val startFraction = ((programme.startEpochSec - startSec).toFloat() / durationSec).coerceIn(0f, 1f)
                    val endFraction = ((programme.endEpochSec - startSec).toFloat() / durationSec).coerceIn(0f, 1f)
                    val blockWidthPx = (endFraction - startFraction) * widthPx
                    if (blockWidthPx > MIN_BLOCK_PX) {
                        val leftPx = startFraction * widthPx
                        Box(
                            modifier =
                                Modifier
                                    .offset { IntOffset(leftPx.roundToInt(), 0) }
                                    .width(with(density) { blockWidthPx.toDp() })
                                    .fillMaxHeight()
                                    .padding(end = 3.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(StrixPalette.SurfaceVariant)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(programme.title, color = StrixPalette.OnBackground, fontSize = 12.sp, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.drawNowMarker(
    window: EpgTimelineWindow,
    clock: State<Long>,
): Modifier =
    drawWithContent {
        drawContent()
        val fraction = (clock.value - window.startSec).toFloat() / window.durationSec
        if (fraction >= 0f && fraction < 1f) {
            val distance = fraction * size.width
            val width = minOf(2.dp.toPx(), size.width - distance)
            val left = if (layoutDirection == LayoutDirection.Ltr) distance else size.width - distance - width
            drawRect(
                color = StrixPalette.Primary,
                topLeft = Offset(left, 0f),
                size = Size(width, size.height),
            )
        }
    }

@Composable
private fun EpgRowSkeleton() {
    Row(modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(LABEL_WIDTH.dp))
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .height(44.dp)
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(StrixPalette.LogoScrim),
        )
    }
}

private fun formatHour(epochSec: Long): String {
    val time = Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).toLocalTime()
    return "%02d:%02d".format(time.hour, time.minute)
}

private const val ROW_HEIGHT = 72
private const val ROW_SPACING = 6
private const val LABEL_WIDTH = 160
private const val MIN_BLOCK_PX = 6f

private const val LANDING_TIMEOUT_MS = 3_000L
private const val FOCUS_FRAMES = 4
