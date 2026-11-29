package dev.strix.core.designsystem.focus

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.strix.core.designsystem.theme.StrixPalette

/**
 * A [FocusRequester] that grabs focus on first composition. Use it to land D-pad
 * focus on a sensible default (first row, play button, …) when a screen appears, so
 * the remote is immediately useful. `requestFocus` is guarded because the target may
 * not be attached on the very first frame.
 */
@Composable
fun rememberInitialFocusRequester(): FocusRequester {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) {
        runCatching { requester.requestFocus() }
    }
    return requester
}

/**
 * The one Strix focus style: while the element holds D-pad focus, a raised fill behind it
 * and a Primary border around it. A [Modifier.Node] that only invalidates its own draw on
 * focus change: no composition state, no recomposition, no layer.
 */
fun Modifier.focusFrame(
    cornerRadius: Dp = 12.dp,
    width: Dp = 2.dp,
    fill: Color = StrixPalette.SurfaceVariant,
    border: Color = StrixPalette.Primary,
): Modifier = this then FocusFrameElement(cornerRadius, width, fill, border)

/** Border-only [focusFrame], for elements that draw their own focused background. */
fun Modifier.focusRing(
    width: Dp = 2.dp,
    cornerRadius: Dp = 12.dp,
): Modifier = focusFrame(cornerRadius = cornerRadius, width = width, fill = Color.Transparent)

private data class FocusFrameElement(
    val cornerRadius: Dp,
    val width: Dp,
    val fill: Color,
    val border: Color,
) : ModifierNodeElement<FocusFrameNode>() {
    override fun create() = FocusFrameNode(cornerRadius, width, fill, border)

    override fun update(node: FocusFrameNode) {
        node.cornerRadius = cornerRadius
        node.width = width
        node.fill = fill
        node.border = border
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusFrame"
    }
}

private class FocusFrameNode(
    var cornerRadius: Dp,
    var width: Dp,
    var fill: Color,
    var border: Color,
) : Modifier.Node(),
    FocusEventModifierNode,
    DrawModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused != focused) {
            focused = focusState.isFocused
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        if (!focused) {
            drawContent()
            return
        }
        val radius = CornerRadius(cornerRadius.toPx())
        if (fill != Color.Transparent) drawRoundRect(fill, cornerRadius = radius)
        drawContent()
        val stroke = width.toPx()
        drawRoundRect(
            color = border,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((cornerRadius.toPx() - stroke / 2).coerceAtLeast(0f)),
            style = Stroke(stroke),
        )
    }
}
