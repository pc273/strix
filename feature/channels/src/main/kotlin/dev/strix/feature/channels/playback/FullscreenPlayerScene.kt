package dev.strix.feature.channels.playback

import android.os.SystemClock
import android.view.LayoutInflater
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.core.model.Channel
import dev.strix.core.model.epg.NowNext
import dev.strix.core.player.playback.StreamPlaybackController
import dev.strix.core.player.playback.StreamPlaybackController.Picture
import dev.strix.feature.channels.R
import dev.strix.feature.channels.components.LoadingSpinner
import kotlinx.coroutines.delay

/**
 * The single floating player, its preview->fullscreen morph, and the fullscreen overlay.
 *
 * The PlayerView always lays out at full-screen size and a [graphicsLayer] scales +
 * translates it into the preview slot when collapsed, animating to identity when
 * expanded — nothing is re-measured per frame, so the morph is smooth on a 2 GB TV and
 * only this subtree recomposes during it. One surface throughout = no black flash.
 *
 * When expanded, OK shows the [PlayerOverlay] or retries an unavailable channel.
 * Back hides the overlay or returns to the channel list.
 */
@UnstableApi
@Composable
fun FullscreenPlayerScene(
    player: ExoPlayer,
    expanded: Boolean,
    hasPreview: Boolean,
    previewHasVideo: Boolean,
    menuOpen: Boolean,
    picture: Picture,
    firstFrame: Boolean,
    buffering: Boolean,
    nextRetryAtMs: Long?,
    sourceAttempt: StreamPlaybackController.SourceAttempt?,
    surfaceView: Boolean,
    statsOverlay: Boolean,
    channel: Channel?,
    epg: NowNext?,
    slotRect: Rect,
    rootWidth: Int,
    rootHeight: Int,
    focus: FocusRequester,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onRetry: () -> Unit,
    onProgrammeInfo: () -> Unit,
    onChannelStep: (Boolean) -> Unit = {},
    onSourceStep: (Boolean) -> Unit = {},
    currentSource: StreamPlaybackController.CurrentSource? = null,
    onOptions: () -> Unit = {},
    /** Swallow the rest of this key press (its release lands on the menu that just opened). */
    onConsumeRelease: (Key) -> Unit = {},
) {
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        // The SurfaceView lab mode cannot be scaled, so it switches instantly.
        animationSpec = if (surfaceView) snap() else tween(durationMillis = MORPH_MS, easing = LinearEasing),
        label = "morph",
    )

    var overlayVisible by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var okDownTime by remember { mutableLongStateOf(-1L) }
    var okKey by remember { mutableStateOf<Key?>(null) }
    // Holding OK opens Sources once the hold is long enough, without waiting for release.
    LaunchedEffect(okDownTime) {
        val down = okDownTime
        if (down < 0) return@LaunchedEffect
        delay(HOLD_FOR_OPTIONS_MS)
        if (okDownTime == down) {
            okDownTime = -1L
            okKey?.let(onConsumeRelease)
            onOptions()
        }
    }

    fun showOverlay() {
        PerfMarks.mark("banner")
        overlayVisible = true
        interaction++
    }

    // Show the overlay when opening fullscreen; clear it when leaving.
    LaunchedEffect(expanded) {
        okDownTime = -1L
        overlayVisible = expanded
        if (expanded) interaction++
    }
    // Deterministic auto-hide: every interaction restarts a single fixed timer.
    LaunchedEffect(interaction, overlayVisible) {
        if (overlayVisible) {
            delay(OVERLAY_TIMEOUT_MS)
            overlayVisible = false
        }
    }

    // Keep the screen awake while fullscreen so the TV never sleeps mid-stream.
    // Tied to [expanded]: the flag clears the moment we leave fullscreen (or dispose).
    val view = LocalView.current
    DisposableEffect(expanded) {
        view.keepScreenOn = expanded
        onDispose { view.keepScreenOn = false }
    }

    // Black scrim behind the player as it grows to fullscreen. Progress is read in the draw
    // phase only, so the morph redraws this box without recomposing or adding a layer.
    Box(
        modifier =
            Modifier.fillMaxSize().drawBehind {
                if (progress > MIN_VISIBLE_PROGRESS) drawRect(Color.Black.copy(alpha = progress))
            },
    )

    // Feedback while there is no picture in fullscreen: a spinner, or a clear message
    // once the channel is declared unavailable — never an endless spinner.
    if (expanded && !menuOpen && picture != Picture.Playing) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (picture == Picture.Unavailable) {
                Column(
                    modifier =
                        Modifier
                            .background(StrixPalette.ScrimBar, RoundedCornerShape(16.dp))
                            .padding(horizontal = 40.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(R.string.channels_channel_unavailable),
                        color = StrixPalette.OnBackground,
                        fontSize = StrixTextSize.Body,
                    )
                    UnavailableRetryHint(nextRetryAtMs)
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    LoadingSpinner()
                    sourceAttempt?.let {
                        Text(
                            stringResource(R.string.channels_trying_backup, it.number, it.total),
                            color = StrixPalette.Muted,
                            fontSize = StrixTextSize.Secondary,
                        )
                    }
                }
            }
        }
    }

    // The morphing player surface (input is handled by the overlay layer below).
    val canRenderPlayer = (hasPreview || expanded) && rootWidth > 0 && rootHeight > 0
    if (canRenderPlayer) {
        val full = Rect(0f, 0f, rootWidth.toFloat(), rootHeight.toFloat())
        val origin = if (slotRect != Rect.Zero) slotRect else full
        val visible = !menuOpen && (expanded || previewHasVideo) && picture == Picture.Playing && firstFrame
        if (surfaceView && expanded) {
            FullscreenSurfacePlayer(player = player, visible = visible)
        } else {
            FloatingPlayer(player = player, origin = origin, full = full, progress = { progress }, visible = visible)
        }
    }
    val showStats = statsOverlay && !menuOpen && (expanded || previewHasVideo)
    if (showStats) PlaybackStatsOverlay(player)

    // A rebuffer or reconnect keeps the last picture; a static chip says why it paused.
    if (expanded && !menuOpen && buffering && picture == Picture.Playing) {
        Box(Modifier.fillMaxSize().padding(top = 36.dp, end = 48.dp), contentAlignment = Alignment.TopEnd) {
            Text(
                text = stringResource(R.string.channels_buffering),
                color = StrixPalette.OnBackground,
                fontSize = StrixTextSize.Secondary,
                modifier =
                    Modifier
                        .background(StrixPalette.Background, RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }

    // Fullscreen input + overlay.
    if (expanded && !menuOpen) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        val current = channel
        val retrySemantics = if (picture == Picture.Unavailable) {
            val status = stringResource(R.string.channels_channel_unavailable)
            val hint = stringResource(R.string.channels_retry_with_ok)
            Modifier.semantics {
                contentDescription = "$status. $hint"
                onClick {
                    onRetry()
                    true
                }
            }
        } else Modifier
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(retrySemantics)
                    .focusRequester(focus)
                    .onFocusChanged { if (!it.isFocused) okDownTime = -1L }
                    .focusable()
                    .onKeyEvent { event ->
                        if (event.key == Key.DirectionCenter || event.key == Key.Enter) {
                            val native = event.nativeKeyEvent
                            if (event.type == KeyEventType.KeyDown && native.repeatCount == 0) {
                                okKey = event.key
                                okDownTime = native.downTime
                            }
                            if (event.type == KeyEventType.KeyUp) {
                                val matchesDown = okDownTime == native.downTime
                                okDownTime = -1L
                                if (matchesDown && !native.isCanceled) {
                                    val heldMs = native.eventTime - native.downTime
                                    when {
                                        heldMs >= HOLD_FOR_OPTIONS_MS -> onOptions()
                                        picture == Picture.Unavailable -> onRetry()
                                        else -> { showOverlay(); onProgrammeInfo() }
                                    }
                                }
                            }
                            return@onKeyEvent true
                        }
                        if (event.key == Key.MediaPlayPause) {
                            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) onPlayPause()
                            return@onKeyEvent true
                        }
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.Back -> {
                                // First Back hides the overlay; a second one exits fullscreen.
                                if (overlayVisible) overlayVisible = false else onBack()
                                true
                            }
                            Key.DirectionUp, Key.DirectionDown, Key.ChannelUp, Key.ChannelDown -> {
                                onChannelStep(event.key == Key.DirectionDown || event.key == Key.ChannelUp)
                                showOverlay()
                                true
                            }
                            Key.DirectionLeft, Key.DirectionRight -> {
                                onSourceStep(event.key == Key.DirectionRight)
                                showOverlay()
                                true
                            }
                            else -> false
                        }
                    },
        ) {
            // Same 200 ms fade, applied per draw call (ModulateAlpha) instead of through an
            // offscreen layer over the video.
            val overlayAlpha by animateFloatAsState(
                targetValue = if (overlayVisible && current != null) 1f else 0f,
                animationSpec = tween(OVERLAY_FADE_MS),
                label = "overlay",
            )
            val overlayShown by remember { derivedStateOf { overlayAlpha > 0f } }
            if (overlayShown && current != null) {
                Box(
                    Modifier.graphicsLayer {
                        alpha = overlayAlpha
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                ) {
                    PlayerOverlayContainer(channel = current, epg = epg, source = currentSource)
                }
            }
        }
    }
}

/** Playback lab: fullscreen PlayerView on a SurfaceView. Alpha cannot hide a SurfaceView, so a black layer does. */
@UnstableApi
@Composable
private fun FullscreenSurfacePlayer(
    player: ExoPlayer,
    visible: Boolean,
) {
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                (LayoutInflater.from(context).inflate(R.layout.strix_player_view_surface, null) as PlayerView).apply {
                    setPlayer(player)
                }
            },
            onReset = null,
            onRelease = { it.player = null },
            update = { it.setPlayer(player) },
        )
        if (!visible) Box(Modifier.fillMaxSize().background(Color.Black))
    }
}

@UnstableApi
@Composable
private fun FloatingPlayer(
    player: ExoPlayer,
    origin: Rect,
    full: Rect,
    progress: () -> Float,
    visible: Boolean,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                // Every morph value is computed in the layer block, so the 300 ms morph only
                // updates layer properties: no recomposition or relayout per frame.
                .graphicsLayer {
                    val p = progress()
                    // Scale/translate the full-size view down into the slot at 0 → identity at 1.
                    scaleX = lerp(origin.width / full.width, 1f, p)
                    scaleY = lerp(origin.height / full.height, 1f, p)
                    translationX = lerp(origin.center.x - full.center.x, 0f, p)
                    translationY = lerp(origin.center.y - full.center.y, 0f, p)
                    val cornerPx = lerp(PREVIEW_RADIUS, 0f, p).dp.toPx()
                    val clipShape = if (cornerPx > 0f) RoundedCornerShape(cornerPx) else RectangleShape
                    // Reveal the video only once the first frame is ready; the slot's logo
                    // (drawn by PreviewPanel underneath) shows until then.
                    alpha = if (visible) 1f else 0f
                    clip = true
                    shape = clipShape
                },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                (LayoutInflater.from(context).inflate(R.layout.strix_player_view, null) as PlayerView).apply {
                    setPlayer(player)
                }
            },
            onReset = null,
            onRelease = { it.player = null },
            update = { it.setPlayer(player) },
        )
    }
}

private const val MORPH_MS = 300
private const val PREVIEW_RADIUS = 16f
private const val OVERLAY_FADE_MS = 200
private const val MIN_VISIBLE_PROGRESS = 0.001f
private const val OVERLAY_TIMEOUT_MS = 4_000L
private const val HOLD_FOR_OPTIONS_MS = 500L

/** "Retrying in 15 s · Press OK to retry now" while an automatic retry is planned; ticks once a second. */
@Composable
private fun UnavailableRetryHint(nextRetryAtMs: Long?) {
    val seconds by produceState<Int?>(null, nextRetryAtMs) {
        val target = nextRetryAtMs ?: return@produceState
        while (true) {
            val left = target - SystemClock.elapsedRealtime()
            value = ((left + 999) / 1000).toInt().coerceAtLeast(1)
            // Wake on the next whole-second boundary.
            delay(if (left > 0) (left - 1) % 1000 + 1 else 1000)
        }
    }
    val text =
        seconds?.let { stringResource(R.string.channels_retrying_in, it) }
            ?: stringResource(R.string.channels_retry_with_ok)
    Text(text, color = StrixPalette.Muted, fontSize = StrixTextSize.Caption)
}
