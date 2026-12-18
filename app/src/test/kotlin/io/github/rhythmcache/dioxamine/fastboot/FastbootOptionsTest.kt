package io.github.rhythmcache.dioxamine.fastboot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastbootOptionsTest {
    @Test
    fun `parseLeadingFlags accepts prefix params used by flashFile`() {
        val argv = listOf("--disable-verity", "--disable-verification", "-S64M", "--slot=a", "--force")
        val (flags, index) = FastbootArgvParser.parseLeadingFlags(argv)
        assertEquals(argv.size, index)
        assertTrue(flags.disableVerity)
        assertTrue(flags.disableVerification)
        assertTrue(flags.force)
        assertEquals("a", flags.slot)
        assertEquals(64L * 1024 * 1024, flags.chunkSize)
        assertTrue(flags.warnings.any { it.contains("--force") })
    }

    @Test
    fun `applySlot handles all and explicit slot`() {
        assertEquals(listOf("vbmeta_a", "vbmeta_b"), FastbootArgvParser.applySlot("vbmeta", "all"))
        assertEquals(listOf("vbmeta_b"), FastbootArgvParser.applySlot("vbmeta", "b"))
        assertEquals(listOf("vbmeta_a"), FastbootArgvParser.applySlot("vbmeta_a", "a"))
        assertEquals(listOf("data"), FastbootArgvParser.applySlot("data", "all"))
    }

    @Test
    fun `unknown options reject`() {
        try {
            FastbootArgvParser.parseLeadingFlags(listOf("--bogus"))
            throw AssertionError("expected exception")
        } catch (e: FastbootExecException) {
            assertEquals(FastbootExecCodes.UNSUPPORTED_ARG, e.code)
        }
    }
}
