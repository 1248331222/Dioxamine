/*
 * Ported from Kyant0/AndroidLiquidGlass (https://github.com/Kyant0/AndroidLiquidGlass),
 * licensed under the Apache License, Version 2.0. Changes: package name, theme colours,
 * and the gesture handling (touch anywhere on the bar; the page switches on release).
 */
package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

@Composable
fun LiquidBottomTabs(
    selectedTabIndex: () -> Int,
    onTabSelected: (index: Int) -> Unit,
    backdrop: Backdrop?,
    tabsCount: Int,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val isLightTheme = !io.github.rhythmcache.dioxamine.core.LocalDarkTheme.current
    // Dioxamine colours: the accent follows the theme instead of the catalog's blue.
    val accentColor = MaterialTheme.colorScheme.primary
    // A tinted base so the bar reads as a panel against the page (light: soft grey, dark: lifted).
    val containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isLightTheme) 0.55f else 0.70f)

    val tabsBackdrop = rememberLayerBackdrop()

    BoxWithConstraints(
        modifier,
        contentAlignment = Alignment.CenterStart
    ) {
        val density = LocalDensity.current
        val tabWidth = with(density) {
            (constraints.maxWidth.toFloat() - 8f.dp.toPx()) / tabsCount
        }

        val offsetAnimation = remember { Animatable(0f) }
        val panelOffset by remember(density) {
            derivedStateOf {
                val fraction = (offsetAnimation.value / constraints.maxWidth).fastCoerceIn(-1f, 1f)
                with(density) {
                    4f.dp.toPx() * fraction.sign * EaseOut.transform(abs(fraction))
                }
            }
        }

        val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
        val animationScope = rememberCoroutineScope()
        var currentIndex by remember { mutableIntStateOf(selectedTabIndex()) }
        var fingerX by remember { mutableFloatStateOf(0f) }
        // Where the finger last was, in slots. Written synchronously on every touch event.
        var requested by remember { mutableFloatStateOf(selectedTabIndex().toFloat()) }
        // Tab the droplet was last centred on, for the haptic tick when crossing a boundary.
        var lastSlot by remember { mutableIntStateOf(selectedTabIndex()) }
        // 0 = resting, 1 = fully dipped. The bar dips a little when the finger lifts.
        val dip = remember { Animatable(0f) }
        val view = LocalView.current

        fun tickIfCrossed(position: Float) {
            val slot = position.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
            if (slot != lastSlot) {
                lastSlot = slot
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
        }

        val dampedDragAnimation = remember(animationScope) {
            DampedDragAnimation(
                animationScope = animationScope,
                initialValue = selectedTabIndex().toFloat(),
                // Wider than the tabs so the droplet can be pulled a little past the ends
                // (rubber band); it always springs back to a real tab on release.
                valueRange = -RUBBER_BAND..((tabsCount - 1) + RUBBER_BAND),
                visibilityThreshold = 0.001f,
                initialScale = 1f,
                pressedScale = 78f / 56f,
                onDragStarted = { position ->
                    // The droplet follows the finger from the moment it goes down, whether
                    // or not it then slides. The page only changes when the finger lifts.
                    fingerX = position.x
                    requested = valueAt(fingerX, tabWidth, tabsCount, density)
                    updateValue(requested)
                    tickIfCrossed(requested)
                },
                onDragStopped = {
                    // Use the position recorded synchronously, so even the quickest tap
                    // selects the tab that was pressed.
                    val targetIndex = requested.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                    // Tell the app straight away. The pressed slot is known synchronously,
                    // so even the quickest tap switches.
                    onTabSelected(targetIndex)
                    currentIndex = targetIndex
                    animateToValue(targetIndex.toFloat())
                    lastSlot = targetIndex
                    animationScope.launch {
                        launch { offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f)) }
                        // The bar settles down a touch and comes back, like a light tap.
                        launch {
                            dip.snapTo(0f)
                            dip.animateTo(1f, spring(0.7f, 1500f))
                            dip.animateTo(0f, spring(0.5f, 420f))
                        }
                    }
                },
                onDrag = { _, dragAmount ->
                    fingerX = fingerX + dragAmount.x
                    requested = valueAt(fingerX, tabWidth, tabsCount, density)
                    updateValue(requested)
                    tickIfCrossed(requested)
                    animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            )
        }
        // Shared with the tab labels: where the droplet ACTUALLY is on each frame, so
        // labels fade and grow smoothly while it travels instead of jumping.
        val dropletPosition = remember(dampedDragAnimation) {
            derivedStateOf { dampedDragAnimation.value.fastCoerceIn(0f, (tabsCount - 1).toFloat()) }
        }

        // A selection made elsewhere (back key, app code) moves the droplet too.
        val externallySelected = selectedTabIndex()
        LaunchedEffect(externallySelected) {
            if (currentIndex != externallySelected) {
                currentIndex = externallySelected
                dampedDragAnimation.animateToValue(externallySelected.toFloat())
            }
        }

        val interactiveHighlight = remember(animationScope) {
            InteractiveHighlight(
                animationScope = animationScope,
                position = { size, offset ->
                    Offset(
                        if (isLtr) (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 0.5f) * tabWidth + panelOffset,
                        size.height / 2f
                    )
                }
            )
        }

        Row(
            Modifier
                .graphicsLayer {
                    translationX = panelOffset
                    translationY = dip.value * 2.5f.dp.toPx()
                }
                .then(
                    if (backdrop != null) Modifier.drawBackdrop(
                    backdrop = backdrop,
                    shape = { Capsule() },
                    effects = {
                        vibrancy()
                        blur(8f.dp.toPx())
                        lens(24f.dp.toPx(), 24f.dp.toPx())
                    },
                    layerBlock = {
                        val progress = dampedDragAnimation.pressProgress
                        val scale = lerp(1f, 1f + 16f.dp.toPx() / size.width, progress)
                        scaleX = scale
                        scaleY = scale
                    },
                    // No white base plate and no drop shadow behind the labels: the labels and
                    // the droplet float directly on the page. The glass still blurs whatever
                    // scrolls underneath.
                    // No highlight either: the default one is a white wash over the whole
                    // capsule, which read as a white plate behind the labels.
                    highlight = null,
                    shadow = null,
                    onDrawSurface = { drawRect(containerColor) },
                // Without a backdrop the base sits on a plain page, so keep it light.
                ) else Modifier.frostedPill(containerColor.copy(alpha = containerColor.alpha * 0.40f))
                )
                // The whole bar takes touches: a press or drag may start on any tab.
                .then(interactiveHighlight.gestureModifier)
                .then(dampedDragAnimation.modifier)
                .then(interactiveHighlight.modifier)
                .height(64f.dp)
                .fillMaxWidth()
                .padding(4f.dp),
            verticalAlignment = Alignment.CenterVertically,
            // The labels are drawn later, above the droplet (see below).
            content = {},
        )

        Box(
            Modifier
                .padding(horizontal = 4f.dp)
                .graphicsLayer {
                    translationX =
                        if (isLtr) dampedDragAnimation.value * tabWidth + panelOffset
                        else size.width - (dampedDragAnimation.value + 1f) * tabWidth + panelOffset
                }
                .then(
                    if (backdrop != null) Modifier.drawBackdrop(
                    backdrop = rememberCombinedBackdrop(backdrop, tabsBackdrop),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        lens(
                            10f.dp.toPx() * progress,
                            14f.dp.toPx() * progress,
                            chromaticAberration = true
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        Highlight.Default.copy(alpha = progress)
                    },
                    shadow = {
                        val progress = dampedDragAnimation.pressProgress
                        Shadow(alpha = progress)
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        InnerShadow(
                            radius = 8f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 10f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                        // Lean into the direction of travel; straightens out when it stops.
                        rotationZ = (velocity * 55f).fastCoerceIn(-9f, 9f)
                        // A long move stretches the droplet while it is under way.
                        val travel = abs(dampedDragAnimation.targetValue - dampedDragAnimation.value)
                        scaleX *= 1f + travel.fastCoerceIn(0f, 0.35f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(
                            accentColor.copy(alpha = if (isLightTheme) 0.18f else 0.24f),
                            alpha = 1f - progress
                        )
                        drawRect(Color.Black.copy(alpha = 0.03f * progress))
                    }
                ) else Modifier.frostedPill(accentColor.copy(alpha = if (isLightTheme) 0.18f else 0.24f))
                )
                .height(56f.dp)
                .fillMaxWidth(1f / tabsCount)
        )

        // Labels go above the droplet. The droplet shows whatever is behind it, which is
        // transparent on most pages but an opaque panel on some (scrcpy); drawing the labels
        // under it hid the selected tab there.
        CompositionLocalProvider(LocalDropletPosition provides dropletPosition) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64f.dp)
                    .padding(4f.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/**
 * Slot position (in tab units) whose droplet is centred on [x]. Past the first or last tab
 * the droplet follows with increasing resistance (rubber band) instead of stopping dead.
 */
private fun valueAt(x: Float, tabWidth: Float, count: Int, density: Density): Float {
    val inset = with(density) { 4f.dp.toPx() }
    // The finger is the CENTRE of the droplet, not its left edge: drop half a slot.
    val raw = (x - inset) / tabWidth - 0.5f
    val last = (count - 1).toFloat()
    val over = when {
        raw < 0f -> raw
        raw > last -> raw - last
        else -> return raw
    }
    // Half the overshoot at first, fading out as it grows, capped at RUBBER_BAND.
    val pulled = 0.5f * over / (1f + 0.8f * abs(over))
    return (if (over < 0f) 0f else last) + pulled.fastCoerceIn(-RUBBER_BAND, RUBBER_BAND)
}

/** How far (in tabs) the droplet can be pulled past either end. */
private const val RUBBER_BAND = 0.22f

/** Where the droplet is, in tab units. Tab labels use it to grow as it approaches. */
val LocalDropletPosition = compositionLocalOf<State<Float>> { mutableFloatStateOf(0f) }
