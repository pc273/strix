package dev.strix.core.designsystem.focus

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceBorder
import androidx.tv.material3.ClickableSurfaceColors
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ClickableSurfaceScale
import dev.strix.core.designsystem.theme.StrixPalette

/**
 * [focusFrame] for tv-material Surfaces. A Surface scales after the caller's modifiers, so
 * its own focused fill, border and scale are used to keep the frame inside the scaled layer.
 */
object StrixFocus {
    const val ROW_SCALE = 1.03f

    @Composable
    @ReadOnlyComposable
    fun rowColors(): ClickableSurfaceColors =
        ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = StrixPalette.OnBackground,
            focusedContainerColor = StrixPalette.SurfaceVariant,
            focusedContentColor = StrixPalette.OnBackground,
            pressedContainerColor = StrixPalette.SurfaceVariant,
            pressedContentColor = StrixPalette.OnBackground,
        )

    @Composable
    @ReadOnlyComposable
    fun rowBorder(cornerRadius: Dp = 12.dp): ClickableSurfaceBorder =
        ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(2.dp, StrixPalette.Primary), shape = RoundedCornerShape(cornerRadius)),
        )

    fun rowScale(): ClickableSurfaceScale = ClickableSurfaceDefaults.scale(focusedScale = ROW_SCALE)

    /** Buttons: a raised solid fill with a hairline border, the same focused fill and border as rows. */
    @Composable
    @ReadOnlyComposable
    fun buttonColors(): ClickableSurfaceColors =
        ClickableSurfaceDefaults.colors(
            containerColor = StrixPalette.Surface,
            contentColor = StrixPalette.OnBackground,
            focusedContainerColor = StrixPalette.SurfaceVariant,
            focusedContentColor = StrixPalette.OnBackground,
            pressedContainerColor = StrixPalette.SurfaceVariant,
            pressedContentColor = StrixPalette.OnBackground,
        )

    @Composable
    @ReadOnlyComposable
    fun buttonBorder(cornerRadius: Dp = 12.dp): ClickableSurfaceBorder =
        ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(1.dp, StrixPalette.Border), shape = RoundedCornerShape(cornerRadius)),
            focusedBorder = Border(BorderStroke(2.dp, StrixPalette.Primary), shape = RoundedCornerShape(cornerRadius)),
        )
}
