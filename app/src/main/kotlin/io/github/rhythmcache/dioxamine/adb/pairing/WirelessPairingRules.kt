package io.github.rhythmcache.dioxamine.adb.pairing

/** Pure endpoint information used to choose a pairing/connect port. */
data class WirelessEndpoint(
    val host: String,
    val port: Int,
    val isSelf: Boolean,
    val serviceType: String,
)

/**
 * Port-selection and validation rules shared by the pairing controller and unit tests.
 * All functions are pure and contain no Android dependencies.
 */
object WirelessPairingRules {
    const val PAIRING_SERVICE = "_adb-tls-pairing._tcp"
    const val CONNECT_SERVICE = "_adb-tls-connect._tcp"

    fun isValidPairingCode(code: String?): Boolean {
        val trimmed = code?.trim() ?: return false
        return trimmed.length == 6 && trimmed.all { it.isDigit() }
    }

    fun isValidPort(port: Int?): Boolean = port != null && port in 1..65535

    /**
     * Self-pairing: only accept candidates that resolve to this device. A remote
     * phone's pairing port must never be used implicitly when the user asked to
     * pair this device with itself.
     */
    fun pickSelfEndpoint(endpoints: List<WirelessEndpoint>, serviceType: String): WirelessEndpoint? =
        endpoints.firstOrNull { it.serviceType == serviceType && it.isSelf && isValidPort(it.port) }

    /** Explicit-host pairing: match the requested host (or explicit port) only. */
    fun pickEndpointForHost(
        endpoints: List<WirelessEndpoint>,
        serviceType: String,
        host: String?,
        explicitPort: Int? = null,
    ): WirelessEndpoint? {
        val cleanHost = host?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val matched = endpoints.filter {
            it.serviceType == serviceType &&
                isValidPort(it.port) &&
                (normalizeHost(it.host) == normalizeHost(cleanHost) ||
                    (explicitPort != null && it.port == explicitPort))
        }
        return if (explicitPort != null) matched.firstOrNull { it.port == explicitPort } ?: matched.firstOrNull()
        else matched.firstOrNull()
    }

    fun normalizeHost(host: String): String =
        host.trim().lowercase().removePrefix("tls:").substringBefore('%')

    /** Localhost is always the right connect target for a self-paired device. */
    fun connectHostFor(requestedHost: String?): String =
        requestedHost?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"

    /**
     * Chooses the connect port after pairing:
     * - self pairing uses a self connect advertisement / localhost probe only
     * - explicit-host pairing uses a connect candidate matching that host
     */
    fun selectConnectPort(
        endpoints: List<WirelessEndpoint>,
        requestedHost: String?,
        localProbePort: Int? = null,
    ): Int? {
        val cleanRequested = requestedHost?.trim().takeUnless { it.isNullOrEmpty() }
        return if (cleanRequested != null && !isLoopbackName(cleanRequested)) {
            pickEndpointForHost(endpoints, CONNECT_SERVICE, cleanRequested)?.port
        } else {
            pickSelfEndpoint(endpoints, CONNECT_SERVICE)?.port
                ?: localProbePort?.takeIf { isValidPort(it) }
        }
    }

    fun isLoopbackName(host: String): Boolean {
        val normalized = normalizeHost(host)
        return normalized == "127.0.0.1" || normalized == "localhost" || normalized == "::1"
    }
}
