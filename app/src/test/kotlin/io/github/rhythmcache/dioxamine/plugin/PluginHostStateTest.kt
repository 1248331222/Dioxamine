package io.github.rhythmcache.dioxamine.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginHostStateTest {
    @Test
    fun firstBackOpensLeavePromptAndCancelForwards() {
        val host = PluginHostState()
        host.openPlugin("p1")
        assertTrue(host.isForeground)

        host.requestLeavePrompt()
        assertTrue(host.leavePromptVisible)
        assertTrue(host.isForeground)

        host.dismissLeavePromptAsCancel()
        assertFalse(host.leavePromptVisible)
        assertEquals(1, host.cancelBackRequest)
        assertTrue(host.isForeground)
    }

    @Test
    fun multiplePluginsStayAliveInBackground() {
        val host = PluginHostState()
        host.openPlugin("p1")
        host.openPlugin("p2")
        assertEquals(listOf("p1", "p2"), host.livePlugins.toList())
        assertEquals("p2", host.foregroundPluginId)
        assertEquals(listOf("p1"), host.backgroundPluginIds)

        host.park()
        assertNull(host.foregroundPluginId)
        assertEquals(listOf("p1", "p2"), host.backgroundPluginIds)

        host.resume("p1")
        assertEquals("p1", host.foregroundPluginId)
        assertEquals(listOf("p2"), host.backgroundPluginIds)
    }

    @Test
    fun closingOnePluginKeepsOthers() {
        val host = PluginHostState()
        host.openPlugin("p1")
        host.openPlugin("p2")
        host.close("p1")
        assertEquals(listOf("p2"), host.livePlugins.toList())
        assertEquals("p2", host.foregroundPluginId)

        host.close("p2")
        assertTrue(host.livePlugins.isEmpty())
        assertNull(host.foregroundPluginId)
        assertFalse(host.isForeground)
    }

    @Test
    fun uninstallRemovesOnlyThatPlugin() {
        val host = PluginHostState()
        host.openPlugin("p1")
        host.openPlugin("p2")
        host.clearUninstalled(setOf("p2"))
        assertEquals(listOf("p2"), host.livePlugins.toList())
        assertEquals("p2", host.foregroundPluginId)
    }
}
