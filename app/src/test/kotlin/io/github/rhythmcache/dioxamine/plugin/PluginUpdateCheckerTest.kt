package io.github.rhythmcache.dioxamine.plugin

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginUpdateCheckerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun testParsePluginUpdateInfoWithChangelog() {
        val payload = """
            {
                "id": "io.github.rhythmcache.dioxamine.xtermterminal",
                "version": "1.0.2",
                "versionCode": 3,
                "download": "https://github.com/dioxamine-plugins/xtermterminal/releases/download/v1.0.2/xtermterminal-1.0.2.zip",
                "changelog": "https://raw.githubusercontent.com/dioxamine-plugins/xtermterminal/main/CHANGELOG.md"
            }
        """.trimIndent()

        val parsed = json.decodeFromString<PluginUpdateInfo>(payload)
        assertEquals("io.github.rhythmcache.dioxamine.xtermterminal", parsed.id)
        assertEquals("1.0.2", parsed.version)
        assertEquals(3, parsed.versionCode)
        assertEquals("https://github.com/dioxamine-plugins/xtermterminal/releases/download/v1.0.2/xtermterminal-1.0.2.zip", parsed.download)
        assertEquals("https://raw.githubusercontent.com/dioxamine-plugins/xtermterminal/main/CHANGELOG.md", parsed.changelog)
    }

    @Test
    fun testParsePluginUpdateInfoWithoutChangelogAndWithExtraFields() {
        val payload = """
            {
                "id": "io.github.rhythmcache.dioxamine.xtermterminal",
                "version": "1.0.2",
                "versionCode": 3,
                "download": "https://github.com/dioxamine-plugins/xtermterminal/releases/download/v1.0.2/xtermterminal-1.0.2.zip",
                "extraField": "somethingExtra"
            }
        """.trimIndent()

        val parsed = json.decodeFromString<PluginUpdateInfo>(payload)
        assertEquals("io.github.rhythmcache.dioxamine.xtermterminal", parsed.id)
        assertEquals("1.0.2", parsed.version)
        assertEquals(3, parsed.versionCode)
        assertNull(parsed.changelog)
    }

    @Test
    fun testUpdateDetectionComparison() {
        val installedVersionCode = 2
        val updateInfo = PluginUpdateInfo(
            id = "test.plugin",
            version = "1.0.2",
            versionCode = 3,
            download = "https://example.com/plugin.zip",
        )

        assertTrue(updateInfo.versionCode > installedVersionCode)

        val olderUpdateInfo = PluginUpdateInfo(
            id = "test.plugin",
            version = "1.0.0",
            versionCode = 2,
            download = "https://example.com/plugin.zip",
        )

        assertFalse(olderUpdateInfo.versionCode > installedVersionCode)
    }

    @Test
    fun testChangelogHttpSchemeValidation() {
        val validHttp = "http://example.com/changelog.md"
        val validHttps = "https://example.com/changelog.md"
        val invalidContent = "content://com.malicious.provider/data"
        val invalidIntent = "intent:#Intent;action=android.intent.action.VIEW;end"
        val invalidFile = "file:///etc/hosts"

        fun isHttpUrl(url: String?): Boolean {
            val trimmed = url?.trim() ?: return false
            return trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
        }

        assertTrue(isHttpUrl(validHttp))
        assertTrue(isHttpUrl(validHttps))
        assertFalse(isHttpUrl(invalidContent))
        assertFalse(isHttpUrl(invalidIntent))
        assertFalse(isHttpUrl(invalidFile))
        assertFalse(isHttpUrl(null))
        assertFalse(isHttpUrl("   "))
    }

    @Test
    fun fetchUpdateReadsLocalFileAndResolvesRelativeDownload() = runBlocking {
        val dir = Files.createTempDirectory("update-local").toFile()
        try {
            val zip = File(dir, "plugin.zip").apply { writeText("dummy") }
            val updateJson = File(dir, "update.json").apply {
                writeText(
                    """
                    {
                      "id": "io.github.tianshu.flash",
                      "version": "0.2.3",
                      "versionCode": 5,
                      "download": "plugin.zip"
                    }
                    """.trimIndent(),
                )
            }
            val info = PluginUpdateChecker.fetchUpdate(updateJson.absolutePath)
            assertNotNull(info)
            assertEquals("io.github.tianshu.flash", info!!.id)
            assertEquals(5, info.versionCode)
            assertEquals(zip.absolutePath, info.download)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchUpdateRejectsInvalidSha256() = runBlocking {
        val dir = Files.createTempDirectory("update-sha").toFile()
        try {
            val updateJson = File(dir, "update.json").apply {
                writeText(
                    """
                    {
                      "id": "io.github.tianshu.flash",
                      "version": "0.2.3",
                      "versionCode": 5,
                      "download": "plugin.zip",
                      "sha256": "not-a-sha"
                    }
                    """.trimIndent(),
                )
            }
            assertNull(PluginUpdateChecker.fetchUpdate(updateJson.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadFileCopiesLocalSource() = runBlocking {
        val dir = Files.createTempDirectory("update-download").toFile()
        try {
            val source = File(dir, "source.zip").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val dest = File(dir, "dest.zip")
            var sawProgress = false
            val ok = PluginUpdateChecker.downloadFile(source.absolutePath, dest) { current, total ->
                sawProgress = true
                assertEquals(source.length(), total)
                assertTrue(current <= total)
            }
            assertTrue(ok)
            assertTrue(sawProgress)
            assertTrue(source.readBytes().contentEquals(dest.readBytes()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readManifestFromZip() {
        val dir = Files.createTempDirectory("update-zip").toFile()
        try {
            val zip = File(dir, "plugin.zip")
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("plugin.json"))
                out.write(
                    """
                    {
                      "schemaVersion": 1,
                      "id": "io.github.tianshu.flash",
                      "name": "天树刷机",
                      "version": "0.2.3",
                      "versionCode": 5,
                      "entry": "index.html"
                    }
                    """.trimIndent().toByteArray(),
                )
                out.closeEntry()
            }
            val manifest = PluginUpdateChecker.readManifestFromZip(zip).getOrThrow()
            assertEquals("io.github.tianshu.flash", manifest.id)
            assertEquals(5, manifest.versionCode)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchUpdateAcceptsFileUriAndValidSha256() = runBlocking {
        val dir = Files.createTempDirectory("update-fileuri").toFile()
        try {
            val zip = File(dir, "plugin.zip").apply { writeText("zip-bytes") }
            val sha = PluginUpdateChecker.sha256Hex(zip)
            val updateJson = File(dir, "update.json").apply {
                writeText(
                    """
                    {
                      "id": "io.github.tianshu.flash",
                      "version": "0.2.3",
                      "versionCode": 5,
                      "download": "plugin.zip",
                      "sha256": "$sha"
                    }
                    """.trimIndent(),
                )
            }
            val info = PluginUpdateChecker.fetchUpdate(updateJson.toURI().toString())
            assertNotNull(info)
            val parsed = info!!
            assertEquals(zip.absolutePath, parsed.download)
            assertEquals(sha, parsed.sha256)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadFileRejectsUnsupportedScheme() = runBlocking {
        val dir = Files.createTempDirectory("update-badscheme").toFile()
        try {
            assertFalse(PluginUpdateChecker.downloadFile("ftp://example.com/plugin.zip", File(dir, "x.zip")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
