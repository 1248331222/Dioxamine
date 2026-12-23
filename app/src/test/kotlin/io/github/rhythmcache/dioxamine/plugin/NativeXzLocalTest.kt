package io.github.rhythmcache.dioxamine.plugin

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/**
 * Exercises the real [NativeXzInputStream] + JNI glue against liblzma.
 *
 * The CI/JVM environment has no Android .so, so this test is skipped unless
 * [ENV_LIB] points at a loadable build of libdioxamine_xz (the native source is
 * identical to the packaged arm64 library; only the C library it links differs).
 */
class NativeXzLocalTest {
    @Test
    fun nativeDecoderRoundTripsXzStream() {
        val library = System.getenv(ENV_LIB)
        assumeTrue("$ENV_LIB not set", library != null)
        NativeXz.loadForTest(library!!)

        val original = ByteArray(3 * 1024 * 1024 + 12345)
        Random(42).nextBytes(original)

        val compressed =
            ByteArrayOutputStream().also { out ->
                XZOutputStream(out, LZMA2Options()).use { it.write(original) }
            }.toByteArray()

        val decoded =
            NativeXzInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }

        assertArrayEquals(original, decoded)
    }

    private companion object {
        private const val ENV_LIB = "DIOXAMINE_XZ_TEST_LIB"
    }
}
