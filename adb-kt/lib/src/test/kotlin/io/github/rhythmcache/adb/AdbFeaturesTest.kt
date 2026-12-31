package io.github.rhythmcache.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbFeaturesTest {
    @Test
    fun `shell_v2 detected from Android device banner`() {
        val banner =
            "device::ro.product.name=foo;ro.product.model=bar;features=shell_v2,cmd,stat_v2"
        assertTrue(AdbFeatures.supportsShellV2(banner))
    }

    @Test
    fun `shell_v2 detected from non-Android banner without Android properties`() {
        // A Linux adbd has no ro.build.version.sdk, but still advertises shell_v2.
        val banner = "device::features=shell_v2,cmd,stat_v2"
        assertTrue(AdbFeatures.supportsShellV2(banner))
    }

    @Test
    fun `shell_v2 absent when peer does not advertise it`() {
        val banner = "device::features=cmd,stat_v2"
        assertFalse(AdbFeatures.supportsShellV2(banner))
    }

    @Test
    fun `shell_v2 absent when banner has no features list`() {
        val banner = "device::ro.product.name=foo;ro.product.model=bar"
        assertFalse(AdbFeatures.supportsShellV2(banner))
        assertTrue(AdbFeatures.parse(banner).isEmpty())
    }

    @Test
    fun `feature list stops at semicolon`() {
        val banner = "device::features=shell_v2,cmd;ro.product.name=foo"
        assertEquals(setOf("shell_v2", "cmd"), AdbFeatures.parse(banner))
    }
}

class AdbShellServiceTest {
    @Test
    fun `interactive v2 service matches AOSP argument order`() {
        assertEquals(
            "shell,v2,pty,TERM=xterm-256color:",
            AdbShellService.interactive(useShellProtocol = true, terminalType = "xterm-256color"),
        )
    }

    @Test
    fun `legacy interactive service always requests pty`() {
        // AOSP host: ShellServiceString(false, "pty", "") -> "shell,pty:".
        // The explicit pty is what fixes input on Linux adbd builds whose
        // empty-command default is a pipe instead of a PTY.
        assertEquals(
            "shell,pty,TERM=xterm-256color:",
            AdbShellService.interactive(useShellProtocol = false, terminalType = "xterm-256color"),
        )
    }

    @Test
    fun `legacy interactive service keeps pty when TERM is empty`() {
        assertEquals(
            "shell,pty:",
            AdbShellService.interactive(useShellProtocol = false, terminalType = ""),
        )
    }
}
