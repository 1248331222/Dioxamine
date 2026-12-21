package io.github.rhythmcache.dioxamine.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginHostStateTest {
    @Test
    fun firstSecondThirdBackPressFollowLeavePolicy() {
        val host = PluginHostState()
        host.openPlugin("p1")

        assertEquals(BackAction.LEAVE_PROMPT, host.onBackPressed())
        assertTrue(host.leavePromptVisible)
        assertTrue(host.isForeground)

        host.dismissLeavePromptAsCancel()
        assertFalse(host.leavePromptVisible)
        assertEquals(1, host.cancelBackRequest)
        assertTrue(host.isForeground)

        assertEquals(BackAction.FORCE_EXIT_PROMPT, host.onBackPressed())
        assertEquals(BackAction.FORCE_EXIT, host.onBackPressed())
        assertNull(host.activePluginId)
        assertFalse(host.isForeground)
    }

    @Test
    fun backgroundingResetsBackCounterAndKeepsInstance() {
        val host = PluginHostState()
        host.openPlugin("p1")
        assertEquals(BackAction.LEAVE_PROMPT, host.onBackPressed())
        host.park()
        assertFalse(host.isForeground)
        assertEquals("p1", host.activePluginId)

        host.resume()
        assertTrue(host.isForeground)
        assertEquals(BackAction.LEAVE_PROMPT, host.onBackPressed())
    }

    @Test
    fun closeDestroysPlugin() {
        val host = PluginHostState()
        host.openPlugin("p1")
        host.close()
        assertNull(host.activePluginId)
        assertFalse(host.isForeground)
        assertFalse(host.leavePromptVisible)
    }

    @Test
    fun uninstalledPluginIsClosed() {
        val host = PluginHostState()
        host.openPlugin("p1")
        host.clearIfUninstalled(setOf("p2"))
        assertNull(host.activePluginId)
    }
}
