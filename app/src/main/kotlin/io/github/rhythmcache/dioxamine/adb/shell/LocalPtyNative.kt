package io.github.rhythmcache.dioxamine.adb.shell

/**
 * Thin JNI bridge to app/src/main/cpp/dioxpty.c.
 *
 * create() returns a packed value: high 32 bits = child pid, low 32 bits =
 * master PTY fd.
 */
internal object LocalPtyNative {
    init {
        System.loadLibrary("dioxpty")
    }

    external fun create(
        shellPath: String,
        env: Array<String>,
        cwd: String?,
        columns: Int,
        rows: Int,
    ): Long

    external fun setSize(fd: Int, columns: Int, rows: Int): Int

    external fun waitFor(pid: Int): Int
}

internal fun unpackPty(value: Long): Pair<Int, Int> =
    Pair(((value shr 32) and 0xffffffffL).toInt(), (value and 0xffffffffL).toInt())
