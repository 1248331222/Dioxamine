package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Height kept free at the bottom of each page for the floating bottom bar (0 when it is off). */
val LocalBottomBarInset = staticCompositionLocalOf { 0.dp }

/**
 * Lets a scrollable list use the strip kept free for the floating bottom bar.
 *
 * The page leaves that strip empty so nothing important hides under the bar. For a list
 * that is wrong: its items were cut off by a blank band above the bar instead of sliding
 * under the glass. This makes the list that much taller, so it draws under the bar, and the
 * list should add the same amount to its bottom content padding so the last item can still
 * scroll clear of the bar.
 */
fun Modifier.drawIntoBottomInset(inset: Dp): Modifier {
    if (inset <= 0.dp) return this
    return this.layout { measurable, constraints ->
        if (!constraints.hasBoundedHeight) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val extra = inset.roundToPx()
        val placeable = measurable.measure(constraints.copy(maxHeight = constraints.maxHeight + extra))
        layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
    }
}
