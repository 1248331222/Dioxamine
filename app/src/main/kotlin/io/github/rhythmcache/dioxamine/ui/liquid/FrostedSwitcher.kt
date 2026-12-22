package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.rhythmcache.dioxamine.core.LocalDarkTheme

/**
 * The same pill switcher as the bottom bar, for places where nothing scrolls behind it.
 * It uses a static frosted surface instead of sampling the page, so it costs nothing extra.
 *
 * @param labels one label per tab, already resolved to strings
 * @param icons optional icon per tab (null for text-only tabs)
 */
@Composable
fun FrostedSwitcher(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    labels: List<String>,
    modifier: Modifier = Modifier,
    icons: List<ImageVector?> = List(labels.size) { null },
) {
    LiquidBottomTabs(
        selectedTabIndex = { selectedIndex },
        onTabSelected = onSelect,
        backdrop = null,
        tabsCount = labels.size,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        labels.forEachIndexed { index, label ->
            LiquidTabItem(icon = icons.getOrNull(index), label = label, index = index)
        }
    }
}

/** A static frosted pill: soft shadow, translucent fill, hairline border and a top highlight. */
@Composable
fun Modifier.frostedPill(fill: Color): Modifier {
    val dark = LocalDarkTheme.current
    val highlight = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.75f)
    val border = if (dark) Color.White.copy(alpha = 0.12f) else Color.White
    val shape = RoundedCornerShape(50)
    return this
        .drawWithContent {
            // Soft shadow: stacked outlines that grow and fade, no blur effect needed.
            val step = 1.7.dp.toPx()
            val radius = size.height / 2f
            val strength = if (dark) 0.20f else 0.09f
            repeat(6) { i ->
                val grow = (6 - i) * step
                drawRoundRect(
                    color = Color.Black.copy(alpha = strength * (i + 1f) / 6f),
                    topLeft = Offset(-grow, -grow + 3f.dp.toPx()),
                    size = Size(size.width + grow * 2f, size.height + grow * 2f),
                    cornerRadius = CornerRadius(radius + grow, radius + grow),
                )
            }
            drawContent()
        }
        .clip(shape)
        // Keep the caller's transparency: the bar asks for a strong base, the droplet for a
        // faint tint. Forcing it high turned the droplet into solid blue and hid its label.
        .background(fill.copy(alpha = (fill.alpha * 0.92f).coerceIn(0f, 1f)))
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    0f to highlight,
                    1f to Color.Transparent,
                    startY = 0f,
                    endY = size.height * 0.5f,
                ),
                topLeft = Offset.Zero,
                size = size,
            )
        }
        .border(1.dp, border, shape)
}
