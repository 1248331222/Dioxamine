package io.github.rhythmcache.dioxamine.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class BundledPluginPackageTest {
    private val zipFile = File("src/main/assets/plugins/tianshu-flash.zip")

    @Test
    fun bundledPackageHasValidManifest() {
        assertTrue("Missing bundled plugin zip", zipFile.isFile)
        val manifestText = ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry("plugin.json")
            assertNotNull("plugin.json missing from zip root", entry)
            zip.getInputStream(entry).bufferedReader().use { it.readText() }
        }
        val manifest = parseManifest(manifestText).getOrThrow()
        assertEquals("io.github.tianshu.flash", manifest.id)
        assertEquals("天树刷机", manifest.name)
        assertEquals("0.4.3", manifest.version)
        assertEquals(25, manifest.versionCode)
        assertTrue(manifest.permissions.common.contains("network"))
    }

    @Test
    fun bundledPackageEntryAndIconExist() {
        val manifestText = ZipFile(zipFile).use { zip ->
            zip.getInputStream(zip.getEntry("plugin.json")).bufferedReader().use { it.readText() }
        }
        val manifest = parseManifest(manifestText).getOrThrow()
        ZipFile(zipFile).use { zip ->
            assertNotNull("entry missing: ${manifest.entry}", zip.getEntry(manifest.entry))
            manifest.icon?.let { icon ->
                assertNotNull("icon missing: $icon", zip.getEntry(icon))
            }
        }
    }

    @Test
    fun bundledPackageHasNoPathTraversal() {
        ZipFile(zipFile).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                assertTrue("Unsafe zip entry: ${entry.name}", !entry.name.contains(".."))
                assertTrue("Absolute zip entry: ${entry.name}", !entry.name.startsWith("/"))
            }
        }
    }
}
