package io.github.rhythmcache.dioxamine.plugin

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDocsAssetsTest {
    private val docsDir = File("src/main/assets/docs")

    @Test
    fun bundledDocsAreCompletePlainTextAndMatchSource() {
        val markdown = File(docsDir, "plugin-development.md")
        val html = File(docsDir, "plugin-development.html")
        val text = File(docsDir, "plugin-development.txt")

        assertTrue("missing ${markdown.path}", markdown.isFile)
        assertTrue("missing ${html.path}", html.isFile)
        assertTrue("missing ${text.path}", text.isFile)

        val markdownText = markdown.readText()
        val htmlText = html.readText()
        val plainText = text.readText()

        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(markdownText.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        assertTrue(htmlText.contains("source-sha256: $digest"))
        assertTrue(htmlText.contains("<body>"))
        assertTrue(htmlText.contains("</html>"))

        assertTrue(plainText.contains("Dioxamine 增强版插件开发文档"))
        assertTrue(plainText.contains("附录：最小可用插件模板"))
        assertTrue(plainText.length > 10_000)
        assertFalse("plain text should not contain Markdown code fences", plainText.contains("```"))
    }
}
