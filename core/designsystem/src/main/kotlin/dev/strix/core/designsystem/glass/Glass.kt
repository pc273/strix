package dev.strix.core.designsystem.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.strix.core.designsystem.theme.StrixPalette

/**
 * Raised surface for header controls and buttons: one solid fill and a hairline border.
 * (Formerly a translucent "glass" gradient; a flat fill reads better over the dark
 * background and is a single cheap draw.)
 */
fun Modifier.glass(shape: Shape = RoundedCornerShape(20.dp)): Modifier =
    this
        .clip(shape)
        .background(StrixPalette.Surface)
        .border(1.dp, StrixPalette.Border, shape)
