package io.github.rhythmcache.dioxamine.plugin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the v0.0.22 Creative Workshop UI decisions: the page keeps the bottom tab as
 * its only title, the intro sentence is the new one, and every supported language
 * carries the "leave plugin" strings instead of falling back to English.
 */
class CreativeWorkshopStringsTest {
    private val resDir = File("src/main/res")
    private val languages =
        listOf(
            "values",
            "values-zh-rCN",
            "values-de",
            "values-es",
            "values-fa",
            "values-hi",
            "values-pt-rBR",
            "values-ru",
        )

    private fun string(
        folder: String,
        name: String,
    ): String? {
        val file = File(resDir, "$folder/strings.xml")
        val pattern = Regex("<string\\s+name=\"$name\"\\s*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
        return pattern.find(file.readText())?.groupValues?.get(1)?.trim()
    }

    @Test
    fun chineseIntroInvitesUsersToBuildTheirOwnTools() {
        val prompt = string("values-zh-rCN", "plugins_docs_prompt")
        assertEquals("创意无限，想打造自己的工具，请参阅", prompt)
        // The link text stays a link: it is appended right after the prompt by PluginsTab.
        assertEquals("创意工坊文档", string("values-zh-rCN", "plugins_docs_link"))
    }

    @Test
    fun everyLanguageHasNewIntroAndLeaveStrings() {
        languages.forEach { folder ->
            val prompt = string(folder, "plugins_docs_prompt")
            assertTrue("$folder prompt is blank", !prompt.isNullOrBlank())
            // PluginsTab appends a space before the clickable link, so prompts stay untrimmed-free.
            assertFalse("$folder prompt should not end with a space", prompt!!.endsWith(" "))
            listOf(
                "plugin_leave_title",
                "plugin_leave_message",
                "plugin_leave_background",
                "plugin_leave_cancel",
                "plugin_leave_exit",
                "plugin_background_running",
                "plugin_background_hint",
                "plugin_background_continue",
                "plugin_background_exit",
                "plugin_background_many_warning",
            ).forEach { name ->
                assertTrue("$folder is missing $name", !string(folder, name).isNullOrBlank())
            }
        }
    }

    @Test
    fun backgroundEntryUsesAPluginNamePlaceholder() {
        languages.forEach { folder ->
            assertEquals(
                "$folder background running string should name the plugin",
                true,
                string(folder, "plugin_background_running")!!.contains("%1\$s"),
            )
        }
    }

    @Test
    fun workshopPageHasNoStandaloneHeading() {
        val source = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginsTab.kt").readText()
        // The old standalone heading above the tabs was removed in v0.0.22.
        assertFalse(
            "PluginsTab must not render a separate R.string.tab_plugins heading",
            source.contains("text = stringResource(R.string.tab_plugins)"),
        )
    }

    @Test
    fun pluginRunnerHasNoFixedHeader() {
        val source = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginRunnerScreen.kt").readText()
        assertFalse("plugin runner must not render a TopAppBar", source.contains("TopAppBar("))
        assertFalse("plugin runner must not show the plugin version in a header", source.contains("\"v\${manifest.version}\""))
    }

    @Test
    fun firstBackOpensLeavePromptWithoutTripleForceExit() {
        val host = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginsScreen.kt").readText()
        val runner = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginRunnerScreen.kt").readText()
        assertFalse("v0.0.27 removed the triple-press force exit", host.contains("FORCE_EXIT"))
        assertFalse("force-exit strings are gone", host.contains("plugin_force_exit_prompt"))
        assertTrue("host owns the back handler", host.contains("BackHandler"))
        assertTrue("first back opens the leave prompt", host.contains("requestLeavePrompt()"))
        // While the prompt is open, back only dismisses it.
        assertTrue(host.contains("host.leavePromptVisible"))
        // A cancelled prompt forwards the back press to an intercepting plugin.
        assertTrue(runner.contains("cancelBackRequest"))
        assertTrue(runner.contains("bridge.dispatchBackButton()"))
    }

    @Test
    fun pluginHostLivesAtRootSupportsMultiBackgroundAndOpaqueFullscreen() {
        val main = File("src/main/kotlin/io/github/rhythmcache/dioxamine/MainActivity.kt").readText()
        val host = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginsScreen.kt").readText()
        val runner = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginRunnerScreen.kt").readText()
        assertTrue("PluginHost is composed at app root", main.contains("PluginHost("))
        assertTrue("PluginHost is outside the tab switch", main.contains("PluginHostState()"))
        assertTrue("workshop tab only shows the list", main.contains("Tab.PLUGINS -> PluginsScreen("))
        assertTrue("multiple live plugins are tracked", host.contains("livePlugins"))
        assertTrue("background ids exclude the foreground", host.contains("backgroundPluginIds"))
        assertTrue("foreground covers with opaque surface", runner.contains(".background(MaterialTheme.colorScheme.surface)"))
        assertTrue("background WebView is explicitly invisible", runner.contains("android.view.View.INVISIBLE"))
        assertTrue("background WebView clears focus", runner.contains("clearFocus()"))
        assertTrue("background WebView container collapses", runner.contains("Modifier.size(0.dp)"))
    }

    @Test
    fun leavePromptOffersThreeChoices() {
        val host = File("src/main/kotlin/io/github/rhythmcache/dioxamine/plugin/PluginsScreen.kt").readText()
        listOf(
            "R.string.plugin_leave_cancel",
            "R.string.plugin_leave_background",
            "R.string.plugin_leave_exit",
        ).forEach { ref ->
            assertTrue("leave prompt must offer $ref", host.contains(ref))
        }
    }
}
