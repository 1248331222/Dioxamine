package io.github.rhythmcache.dioxamine.adb.pairing

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbPairingControllerTest {
    @After
    fun tearDown() {
        AdbPairingController.resetForTest()
    }

    @Test
    fun acceptsCodeBeforePortAndCompletesWhenPortArrives() = runBlocking {
        AdbPairingController.resetForTest()
        AdbPairingController.setLocalDiscoveryOverride(40000)
        val id = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)

        assertTrue(AdbPairingController.submitCode(id, "123456"))
        var state = AdbPairingController.getSession(id)
        assertEquals("waiting", state?.status)
        assertTrue(state?.codeReceived == true)

        assertTrue(AdbPairingController.submitPort(id, 41235))
        state = AdbPairingController.waitForSession(id, 2_000L)
        assertNotNull(state)
        assertEquals("success", state?.status)
        assertEquals(41235, state?.pairingPort)
    }

    @Test
    fun rejectsMalformedCodeAndInvalidPort() {
        val id = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        assertFalse(AdbPairingController.submitCode(id, "12345"))
        assertFalse(AdbPairingController.submitCode(id, "12345a"))
        assertFalse(AdbPairingController.submitCode(id, "123456", port = 0))
        assertFalse(AdbPairingController.submitCode(id, "123456", port = 70000))
        assertEquals("waiting", AdbPairingController.getSession(id)?.status)
    }

    @Test
    fun cancelPreventsLaterCodeAcceptance() = runBlocking {
        val id = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        AdbPairingController.cancelSession(id)
        val state = AdbPairingController.getSession(id)
        assertEquals("cancelled", state?.status)
        assertEquals("CANCELLED", state?.errorCode)
        assertFalse(AdbPairingController.submitCode(id, "123456", 41235))
        assertFalse(AdbPairingController.submitPort(id, 41235))
    }

    @Test
    fun newSessionSupersedesOldSessionInput() {
        val first = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        val second = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        assertFalse(first == second)
        assertFalse(AdbPairingController.submitCode(first, "123456", 41235))
        assertTrue(AdbPairingController.submitCode(second, "654321", 41236))
    }

    @Test
    fun explicitPortWinsOverDetectedPort() = runBlocking {
        val id = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        assertTrue(AdbPairingController.submitCode(id, "123456", 41236))
        val state = AdbPairingController.waitForSession(id, 2_000L)
        assertEquals("success", state?.status)
        assertEquals(41236, state?.pairingPort)
    }

    @Test
    fun clearTerminalStateOnlyClearsFinishedSession() {
        val id = AdbPairingController.startSessionForTest(timeoutMs = 10_000L)
        AdbPairingController.clearTerminalState()
        assertNotNull(AdbPairingController.getSession(id))

        AdbPairingController.cancelSession(id)
        AdbPairingController.clearTerminalState()
        assertEquals(null, AdbPairingController.getSession())
    }
}
