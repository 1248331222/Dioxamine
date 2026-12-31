package io.github.rhythmcache.dioxamine.adb.shell

import android.content.Context
import java.io.File

/**
 * Builds the environment for the local PTY shell.
 *
 * The only thing injected into shell startup is the `adb` function; all other
 * state is ordinary environment variables. We deliberately do not execute a
 * script from app-private storage (targetSdk 36 W^X restrictions); mksh sources
 * $ENV directly instead.
 */
object LocalShellEnvironment {
    fun prepare(context: Context): Prepared {
        val root = File(context.filesDir, "shell").apply { mkdirs() }
        val home = File(root, "home").apply { mkdirs() }
        val tmp = File(root, "tmp").apply { mkdirs() }
        val envScript = File(root, "env.sh")
        val socket = ShellAdbBridge.socketName
        val helper = File(context.applicationInfo.nativeLibraryDir, "libdioxadb.so").absolutePath

        val script = """
            # Sourced by mksh for each interactive local shell window.
            if [ -x "@HELPER@" ] && [ -n "@SOCKET@" ]; then
              adb() {
                "@HELPER@" "@ARGS@"
              }
            fi
        """.trimIndent()
            .replace("@HELPER@", "\$DIOX_ADB_HELPER")
            .replace("@SOCKET@", "\$DIOX_ADB_SOCKET")
            .replace("@ARGS@", "\$@")
        envScript.writeText(script + "\n")

        val path = listOf(
            "/system/bin",
            "/system/xbin",
            "/product/bin",
            "/apex/com.android.runtime/bin",
            File(home, "bin").absolutePath,
        ).joinToString(":")

        val env = arrayOf(
            "HOME=${home.absolutePath}",
            "TMPDIR=${tmp.absolutePath}",
            "PATH=$path",
            "SHELL=/system/bin/sh",
            "TERM=xterm-256color",
            "ENV=${envScript.absolutePath}",
            "DIOX_ADB_SOCKET=$socket",
            "DIOX_ADB_HELPER=$helper",
            "LANG=en_US.UTF-8",
            "LC_ALL=en_US.UTF-8",
        )
        return Prepared(home = home, env = env, adbSocketPath = socket, adbHelperPath = helper)
    }

    data class Prepared(
        val home: File,
        val env: Array<String>,
        val adbSocketPath: String,
        val adbHelperPath: String,
    )
}
