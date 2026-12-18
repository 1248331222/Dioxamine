package io.github.rhythmcache.dioxamine.plugin

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PluginDocsContent(
    val html: String,
    val plainText: String,
)

internal object PluginDocs {
    private const val HTML_ASSET = "docs/plugin-development.html"
    private const val TEXT_ASSET = "docs/plugin-development.txt"

    suspend fun load(context: Context): Result<PluginDocsContent> = withContext(Dispatchers.IO) {
        runCatching {
            PluginDocsContent(
                html = readAsset(context, HTML_ASSET),
                plainText = readAsset(context, TEXT_ASSET),
            )
        }
    }

    fun renderHtml(html: String, colors: PluginDocsColors): String {
        val style = """
            <style>
            :root {
              --text: ${colors.text.toCss()};
              --link: ${colors.link.toCss()};
              --code-bg: ${colors.codeBackground.toCss()};
              --border: ${colors.border.toCss()};
            }
            </style>
        """.trimIndent()
        return html.replaceFirst("</head>", "$style</head>")
    }

    private fun readAsset(context: Context, path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
}

internal data class PluginDocsColors(
    val text: Color,
    val link: Color,
    val codeBackground: Color,
    val border: Color,
)

private fun Color.toCss(): String {
    val argb = toArgb()
    val red = (argb shr 16) and 0xFF
    val green = (argb shr 8) and 0xFF
    val blue = argb and 0xFF
    return "rgb($red, $green, $blue)"
}
