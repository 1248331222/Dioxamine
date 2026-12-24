package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import kotlin.math.abs

/** True when the liquid glass bottom bar is in use, so other glass surfaces may follow. */
val LocalLiquidGlassEnabled = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
fun RowScope.LiquidTabItem(
    icon: ImageVector?,
    label: String,
    index: Int,
    enabled: Boolean = true,
    badgeCount: Int = 0,
) {
    val accent = MaterialTheme.colorScheme.primary
    val neutral = MaterialTheme.colorScheme.onSurface
    if (icon == null) {
        // Text-only tab: a single label whose colour blends towards the accent as the
        // droplet arrives. (Two stacked copies did not render for text-only tabs.)
        val position = LocalDropletPosition.current
        val closeness = if (enabled) (1f - abs(position.value - index)).fastCoerceIn(0f, 1f) else 0f
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer {
                    val scale = 1f + 0.12f * closeness
                    scaleX = scale
                    scaleY = scale
                    alpha = if (enabled) 1f else 0.38f
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = lerp(neutral, accent, closeness),
                maxLines = 1,
            )
        }
        return
    }
    val position = LocalDropletPosition.current
    Box(
        modifier = Modifier.weight(1f).fillMaxHeight(),
        contentAlignment = Alignment.Center,
    ) {
        @Composable
        fun Label(tint: Color, isAccentCopy: Boolean) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .graphicsLayer {
                        val closeness = (1f - abs(position.value - index)).fastCoerceIn(0f, 1f)
                        if (isAccentCopy) {
                            val scale = 1f + 0.12f * closeness
                            scaleX = scale
                            scaleY = scale
                            alpha = closeness
                        } else {
                            alpha = 1f - closeness
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (icon != null) {
                    Icon(
                        icon,
                        contentDescription = if (isAccentCopy) null else label,
                        tint = tint,
                        modifier = Modifier.size(25.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                } else if (!isAccentCopy) {
                    // No icon: keep the label accessible without drawing anything extra.
                    Spacer(Modifier.height(0.dp))
                }
                Text(label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1)
            }
        }
        Label(tint = neutral, isAccentCopy = false)
        Label(tint = accent, isAccentCopy = true)
        if (badgeCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 10.dp)
                    .background(MaterialTheme.colorScheme.error, RoundedCornerShape(50))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text(
                    text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onError,
                    maxLines = 1,
                )
            }
        }
    }
}
