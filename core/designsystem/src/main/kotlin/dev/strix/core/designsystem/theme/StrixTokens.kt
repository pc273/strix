package dev.strix.core.designsystem.theme

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Text sizes for a 10-foot UI. Nothing goes below 16 sp: at 40 channels there is room,
 * and small type is the first thing lost on a TV across the room. Change sizes here only.
 */
object StrixTextSize {
    /** Hints, counts, times, captions. */
    val Caption = 16.sp

    /** Secondary lines: programme titles, descriptions, status text. */
    val Secondary = 18.sp

    /** Primary lines: channel names, menu rows, buttons. */
    val Body = 20.sp

    /** Screen and page titles. */
    val Title = 32.sp

    /** The channel-number OSD. */
    val Keypad = 44.sp
}

/** TV overscan-safe margins (5% / 5% of a 960x540 dp screen). */
object StrixSpacing {
    val SafeHorizontal = 48.dp
    val SafeVertical = 27.dp
}
