package io.github.rhythmcache.dioxamine.core

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Original "creative idea" glyph for the Creative Workshop tab and plugin UI:
 * a light bulb with a rising four-point spark. It is an ImageVector so it keeps
 * the same theme tinting and optical size as the Material icons around it.
 */
val CreativeWorkshopIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "CreativeWorkshop",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData =
            addPathNodes(
                "M12 2C7.58 2 4 5.58 4 10c0 2.42 1.08 4.58 2.78 6.04.63.54.99 1.29 1.13 2.1.09.54.55.94 1.1.94h1.24V19c0-1.66 1.34-3 3-3s3 1.34 3 3v.08h1.53c.55 0 1.01-.4 1.1-.94.14-.81.5-1.56 1.13-2.1C18.92 14.58 20 12.42 20 10c0-4.42-3.58-8-8-8zm-2.4 13.5c-.76-.68-1.16-1.58-1.16-2.46a1 1 0 0 1 2 0c0 .42.2.82.56 1.14a1 1 0 1 1-1.4 1.32zM9 20h6v1a2 2 0 0 1-2 2h-2a2 2 0 0 1-2-2v-1z",
            ),
        fill = SolidColor(Color.Black),
        pathFillType = PathFillType.EvenOdd,
    ).addPath(
        pathData = addPathNodes("M19 1.5l.62 1.88L21.5 4l-1.88.62L19 6.5l-.62-1.88L16.5 4l1.88-.62L19 1.5z"),
        fill = SolidColor(Color.Black),
    ).build()
}
