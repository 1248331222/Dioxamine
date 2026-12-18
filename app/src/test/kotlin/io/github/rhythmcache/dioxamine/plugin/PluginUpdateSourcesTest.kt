package io.github.rhythmcache.dioxamine.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PluginUpdateSourcesTest {
    @Test
    fun supportedSources() {
        assertTrue(PluginUpdateSources.isSupported("https://example.com/update.json"))
        assertTrue(PluginUpdateSources.isSupported("http://example.com/update.json"))
        assertTrue(PluginUpdateSources.isSupported("file:///sdcard/update.json"))
        assertTrue(PluginUpdateSources.isSupported("content://com.example.provider/update.json"))
        assertTrue(PluginUpdateSources.isSupported("/sdcard/1/1d/update.json"))
        assertFalse(PluginUpdateSources.isSupported("ftp://example.com/update.json"))
        assertFalse(PluginUpdateSources.isSupported("intent:#Intent;end"))
        assertFalse(PluginUpdateSources.isSupported("update.json"))
        assertFalse(PluginUpdateSources.isSupported("   "))
    }

    @Test
    fun resolvesRelativeHttpDownload() {
        assertEquals(
            "https://example.com/releases/plugin.zip",
            PluginUpdateSources.resolveRelative("https://example.com/update.json", "releases/plugin.zip"),
        )
        assertEquals(
            "https://example.com/plugin.zip",
            PluginUpdateSources.resolveRelative("https://example.com/path/update.json", "../plugin.zip"),
        )
    }

    @Test
    fun resolvesRelativeLocalDownload() {
        assertEquals(
            "/tmp/plugin-dir/plugin.zip",
            PluginUpdateSources.resolveRelative("/tmp/plugin-dir/update.json", "plugin.zip"),
        )
        assertEquals(
            "/tmp/plugin.zip",
            PluginUpdateSources.resolveRelative("/tmp/plugin-dir/update.json", "../plugin.zip"),
        )
    }

    @Test
    fun localFileHandlesPathAndFileUri() {
        assertEquals(File("/sdcard/update.json"), PluginUpdateSources.localFile("/sdcard/update.json"))
        val file = PluginUpdateSources.localFile("file:///sdcard/1/1d/%E6%9B%B4%E6%96%B0.json")
        assertNotNull(file)
        assertTrue(file!!.path.endsWith("更新.json"))
        assertNull(PluginUpdateSources.localFile("https://example.com/update.json"))
    }
}
