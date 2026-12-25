package io.github.rhythmcache.dioxamine.fastboot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidInfoTest {
    @Test
    fun `parses require reject and require-for-product`() {
        val requirements =
            AndroidInfo.parse(
                """
                require product=alpha|beta
                reject product=gamma
                require-for-product:alpha version-bootloader=1.2*
                require partition-exists=vendor
                """.trimIndent(),
            )
        assertEquals(4, requirements.size)
        assertEquals("product", requirements[0].name)
        assertFalse(requirements[0].invert)
        assertEquals(listOf("alpha", "beta"), requirements[0].options)
        assertTrue(requirements[1].invert)
        assertEquals("alpha", requirements[2].product)
        assertEquals("version-bootloader", requirements[2].name)
        assertTrue(requirements[3].partitionExists)
    }

    @Test
    fun `board is treated as product`() {
        val requirement = AndroidInfo.parse("require board=alpha").single()
        assertEquals("product", requirement.name)
    }

    @Test
    fun `check passes matching values and fails mismatches`() = runBlocking {
        val vars = mapOf("product" to "alpha", "version-bootloader" to "1.2.3", "has-slot:vendor" to "yes")
        val requirements = AndroidInfo.parse("require product=alpha\nrequire version-bootloader=1.2*\nrequire partition-exists=vendor")
        AndroidInfoChecker.check(requirements, { vars[it] }, force = false, onInfo = {})
    }

    @Test
    fun `check throws mismatch unless forced`() = runBlocking {
        val requirements = AndroidInfo.parse("require product=alpha")
        val error = assertThrows(FastbootExecException::class.java) {
            runBlocking {
                AndroidInfoChecker.check(requirements, { "beta" }, force = false, onInfo = {})
            }
        }
        assertEquals(FastbootExecCodes.ANDROID_INFO_MISMATCH, error.code)

        val warnings = mutableListOf<String>()
        AndroidInfoChecker.check(requirements, { "beta" }, force = true, onInfo = { warnings += it })
        assertTrue(warnings.single().contains("WARNING"))
    }

    @Test
    fun `require-for-product only applies to matching product`() = runBlocking {
        val requirements = AndroidInfo.parse("require-for-product:gamma version-bootloader=9")
        AndroidInfoChecker.check(requirements, { if (it == "product") "alpha" else null }, force = false, onInfo = {})
    }
}
