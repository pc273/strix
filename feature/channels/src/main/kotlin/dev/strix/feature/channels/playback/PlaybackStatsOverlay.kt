package dev.strix.feature.channels.playback

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Text
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.core.player.playback.PlaybackDiagnostics
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Playback lab readout for devices without ADB: decoder, picture format, dropped frames,
 * rebuffers, buffer, speed and display. Updates once a second; nothing runs when it is off.
 */
@UnstableApi
@Composable
internal fun PlaybackStatsOverlay(player: ExoPlayer) {
    val diagnostics = remember(player) { PlaybackDiagnostics(player) }
    DisposableEffect(diagnostics) { onDispose { diagnostics.close() } }
    val view = LocalView.current
    val densityDpi = LocalContext.current.resources.displayMetrics.densityDpi
    val text by produceState("", diagnostics) {
        while (true) {
            val s = diagnostics.snapshot()
            val refresh = view.display?.refreshRate ?: 0f
            value =
                listOf(
                    "decoder ${s.decoder ?: "-"}",
                    "video ${s.width}x${s.height} @ ${format(s.frameRate)} fps",
                    "dropped ${s.droppedFrames} · rebuffers ${s.rebuffers} (${s.rebufferMs / 1000} s)",
                    "buffer ${format(s.bufferedMs / 1000f)} s · speed ${format(s.speed)}x",
                    "display ${format(refresh)} Hz · ${densityDpi} dpi · Android ${Build.VERSION.RELEASE}",
                ).joinToString("\n")
            delay(REFRESH_MS)
        }
    }
    Box(Modifier.fillMaxSize().padding(top = 24.dp, start = 24.dp), contentAlignment = Alignment.TopStart) {
        Text(
            text = text,
            color = StrixPalette.OnBackground,
            fontSize = StrixTextSize.Caption,
            lineHeight = 22.sp,
            modifier =
                Modifier
                    .background(StrixPalette.Background, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

private fun format(value: Float) = String.format(Locale.US, "%.2f", value)

private const val REFRESH_MS = 1_000L
