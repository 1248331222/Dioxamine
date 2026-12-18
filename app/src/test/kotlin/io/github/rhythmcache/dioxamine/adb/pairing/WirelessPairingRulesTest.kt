package io.github.rhythmcache.dioxamine.adb.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessPairingRulesTest {
    private fun endpoint(
        host: String,
        port: Int,
        self: Boolean = host == "127.0.0.1",
        type: String = WirelessPairingRules.PAIRING_SERVICE,
    ) = WirelessEndpoint(host, port, self, type)

    @Test
    fun pairingCodeMustBeSixDigits() {
        assertTrue(WirelessPairingRules.isValidPairingCode("123456"))
        assertTrue(WirelessPairingRules.isValidPairingCode(" 123456 "))
        assertFalse(WirelessPairingRules.isValidPairingCode("12345"))
        assertFalse(WirelessPairingRules.isValidPairingCode("12345a"))
        assertFalse(WirelessPairingRules.isValidPairingCode(null))
    }

    @Test
    fun portRangeIsValidated() {
        assertTrue(WirelessPairingRules.isValidPort(1))
        assertTrue(WirelessPairingRules.isValidPort(65535))
        assertFalse(WirelessPairingRules.isValidPort(0))
        assertFalse(WirelessPairingRules.isValidPort(-1))
        assertFalse(WirelessPairingRules.isValidPort(65536))
        assertFalse(WirelessPairingRules.isValidPort(null))
    }

    @Test
    fun selfPairingNeverPicksRemotePhonePort() {
        val endpoints = listOf(
            endpoint("192.168.1.50", 41235, self = false),
            endpoint("192.168.1.50", 37123, self = false, type = WirelessPairingRules.CONNECT_SERVICE),
            endpoint("192.168.1.20", 5555, self = false, type = WirelessPairingRules.CONNECT_SERVICE),
        )
        assertNull(WirelessPairingRules.pickSelfEndpoint(endpoints, WirelessPairingRules.PAIRING_SERVICE))
        assertNull(WirelessPairingRules.selectConnectPort(endpoints, requestedHost = null))
        assertNull(WirelessPairingRules.selectConnectPort(endpoints, requestedHost = "127.0.0.1"))
    }

    @Test
    fun selfPairingPicksOwnAdvertisement() {
        val endpoints = listOf(
            endpoint("192.168.1.50", 41235, self = false),
            endpoint("192.168.1.23", 41236, self = true),
        )
        val picked = WirelessPairingRules.pickSelfEndpoint(endpoints, WirelessPairingRules.PAIRING_SERVICE)
        assertEquals(41236, picked?.port)
    }

    @Test
    fun connectPortForSelfUsesSelfAdvertisementOrLocalProbe() {
        val remoteOnly = listOf(
            endpoint("192.168.1.50", 37123, self = false, type = WirelessPairingRules.CONNECT_SERVICE),
        )
        assertNull(WirelessPairingRules.selectConnectPort(remoteOnly, null, localProbePort = null))
        assertEquals(5555, WirelessPairingRules.selectConnectPort(remoteOnly, null, localProbePort = 5555))

        val self = remoteOnly + endpoint("127.0.0.1", 37124, self = true, type = WirelessPairingRules.CONNECT_SERVICE)
        assertEquals(37124, WirelessPairingRules.selectConnectPort(self, "localhost", localProbePort = 5555))
    }

    @Test
    fun remotePairingMatchesExplicitHostOnly() {
        val endpoints = listOf(
            endpoint("192.168.1.50", 37123, self = false, type = WirelessPairingRules.CONNECT_SERVICE),
            endpoint("192.168.1.51", 37124, self = false, type = WirelessPairingRules.CONNECT_SERVICE),
            endpoint("127.0.0.1", 5555, self = true, type = WirelessPairingRules.CONNECT_SERVICE),
        )
        assertEquals(
            37123,
            WirelessPairingRules.selectConnectPort(endpoints, requestedHost = "192.168.1.50"),
        )
        assertNull(
            WirelessPairingRules.selectConnectPort(
                endpoints.filter { it.host != "192.168.1.50" },
                requestedHost = "192.168.1.50",
            ),
        )
    }

    @Test
    fun explicitPairingEndpointCanMatchPort() {
        val endpoints = listOf(
            endpoint("192.168.1.50", 41235, self = false),
            endpoint("192.168.1.50", 41236, self = false),
        )
        val picked = WirelessPairingRules.pickEndpointForHost(
            endpoints,
            WirelessPairingRules.PAIRING_SERVICE,
            host = "192.168.1.50",
            explicitPort = 41236,
        )
        assertEquals(41236, picked?.port)
        assertNull(
            WirelessPairingRules.pickEndpointForHost(
                endpoints,
                WirelessPairingRules.PAIRING_SERVICE,
                host = "192.168.1.99",
            ),
        )
    }

    @Test
    fun loopbackNamesAreRecognized() {
        assertTrue(WirelessPairingRules.isLoopbackName("127.0.0.1"))
        assertTrue(WirelessPairingRules.isLoopbackName("localhost"))
        assertTrue(WirelessPairingRules.isLoopbackName("::1"))
        assertFalse(WirelessPairingRules.isLoopbackName("192.168.1.23"))
    }
}
