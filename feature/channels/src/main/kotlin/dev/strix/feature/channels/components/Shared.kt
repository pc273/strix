package dev.strix.feature.channels.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceColors
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.strix.core.designsystem.focus.StrixFocus
import dev.strix.core.designsystem.theme.StrixPalette
import dev.strix.core.designsystem.theme.StrixTextSize

/** A focusable button in the shared Strix focus style. */
@Composable
fun GlassButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = StrixFocus.buttonColors(),
        border = StrixFocus.buttonBorder(14.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        modifier = modifier,
    ) {
        Text(
            text = label,
            fontSize = StrixTextSize.Secondary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

/** Centred status: a heading, an optional hint, and a spinner while [loading]. */
@Composable
fun CenterMessage(
    text: String,
    hint: String? = null,
    loading: Boolean = false,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (loading) LoadingSpinner()
            Text(text = text, color = StrixPalette.OnBackground, fontSize = StrixTextSize.Body)
            hint?.let { Text(text = it, color = StrixPalette.Muted, fontSize = StrixTextSize.Secondary) }
        }
    }
}

/** A lightweight indeterminate spinner (one arc, no per-item allocations). */
@Composable
fun LoadingSpinner() {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(SPINNER_PERIOD_MS, easing = LinearEasing)),
        label = "angle",
    )
    Canvas(modifier = Modifier.size(48.dp)) {
        rotate(angle) {
            drawArc(
                color = StrixPalette.OnBackground,
                startAngle = 0f,
                sweepAngle = 270f,
                useCenter = false,
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/** Transparent surface colors so our own glass/background shows through the TV Surface. */
@Composable
fun transparentSurfaceColors(): ClickableSurfaceColors =
    ClickableSurfaceDefaults.colors(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        pressedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
    )

private const val SPINNER_PERIOD_MS = 900
