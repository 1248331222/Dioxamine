package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import io.github.rhythmcache.dioxamine.core.LocalDarkTheme

/**
 * A card in the same "frosted" look as the liquid glass bars.
 *
 * Cards sit on the flat page background, so there is nothing behind them to blur: a real
 * backdrop effect would only cost battery. This is a static look instead: a slightly
 * translucent surface, a highlight along the top edge, a hairline border and a soft shadow
 * that fades out. It draws nothing per frame beyond the card itself.
 *
 * Drop-in for the Material `Card` calls used in the app: same content scope.
 */
@Composable
fun FrostedCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = LocalDarkTheme.current
    val highlight = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.95f)
    val border = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.95f)
    val shadowAlpha = if (dark) 0.55f else 0.26f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawWithContent {
                // Soft shadow without a blur effect (which did not render on some devices):
                // several rounded outlines of increasing size and decreasing opacity are
                // stacked under the card, so the edge fades out. Painted outside the card's
                // bounds, so no layout space is added.
                // A narrow, light shadow: a few outlines that grow only slightly, so the card
                // does not end up wrapped in a wide grey halo.
                val layers = 4
                val step = 1.1.dp.toPx()
                val lift = 2.5f.dp.toPx()
                val radius = 20f.dp.toPx()
                repeat(layers) { i ->
                    // i = 0 is the outermost (faintest) outline.
                    val grow = (layers - i) * step
                    val alpha = shadowAlpha * 0.16f * (i + 1f) / layers
                    drawRoundRect(
                        color = Color.Black.copy(alpha = alpha),
                        topLeft = Offset(-grow, -grow + lift),
                        size = Size(size.width + grow * 2f, size.height + grow * 2f),
                        cornerRadius = CornerRadius(radius + grow, radius + grow),
                    )
                }
                drawContent()
            },
       ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor.copy(alpha = 0.90f),
            // Say which text colour goes with the surface. The tinted colour is not one
            // Material recognises, so without this the text could stay black in dark mode.
            contentColor = contentColor ?: contentColorFor(containerColor),
            border = BorderStroke(1.dp, border),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        drawContent()
                        val corner = CornerRadius(20f.dp.toPx(), 20f.dp.toPx())
                        // Highlight along the top edge: bright at the rim, fading downwards,
                        // and a thinner glint along the left and right shoulders.
                        val fade = size.height * 0.45f
                        clipPath(Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, corner, corner)) }) {
                            drawRect(
                                brush = Brush.verticalGradient(
                                    0f to highlight,
                                    0.10f to highlight.copy(alpha = highlight.alpha * 0.35f),
                                    1f to Color.Transparent,
                                    startY = 0f,
                                    endY = fade,
                                ),
                                topLeft = Offset.Zero,
                                size = Size(size.width, fade),
                            )
                        }
                        drawRoundRect(
                            color = highlight.copy(alpha = highlight.alpha * 0.9f),
                            cornerRadius = corner,
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                    },
            ) {
                Column(content = content)
            }
        }
    }
}
