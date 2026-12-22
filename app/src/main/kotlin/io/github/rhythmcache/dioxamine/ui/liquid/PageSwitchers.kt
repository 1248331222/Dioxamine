package io.github.rhythmcache.dioxamine.ui.liquid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Selection state of the switchers on the ADB, Fastboot and scrcpy pages.
 *
 * The liquid glass switchers are drawn above the page (in MainActivity, from the same
 * backdrop as the bottom bar), so they cannot live inside the page's own state. Each page
 * keeps its local state in step with the matching object here.
 */
object AdbSwitcher {
    var selected by mutableStateOf(0)
    /** False while the ADB page shows a mode that has no switcher (sideload / rescue). */
    var visible by mutableStateOf(true)
}

object FastbootSwitcher {
    var selected by mutableStateOf(0)
}

object ScrcpySwitcher {
    var selected by mutableStateOf(0)
    /** Top of the lower panel, in root coordinates. The switcher is placed just below it. */
    var panelTop by mutableStateOf(0f)
    /** False while mirroring is full screen and the panel is not shown. */
    var panelVisible by mutableStateOf(false)
    /** The first two tabs need a connected device. */
    var deviceConnected by mutableStateOf(false)
}
