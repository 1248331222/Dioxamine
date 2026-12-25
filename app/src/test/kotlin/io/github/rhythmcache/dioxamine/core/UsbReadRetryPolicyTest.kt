package io.github.rhythmcache.dioxamine.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbReadRetryPolicyTest {
    @Test
    fun `retries a failed read twice before giving up`() {
        assertTrue(UsbReadRetryPolicy.shouldRetry(1))
        assertTrue(UsbReadRetryPolicy.shouldRetry(2))
        assertFalse(UsbReadRetryPolicy.shouldRetry(3))
    }
}
