package io.github.rhythmcache.dioxamine.adb.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import io.github.rhythmcache.adb.AdbClient
import io.github.rhythmcache.adb.pairing.PeerInfoBuilder
import io.github.rhythmcache.dioxamine.adb.AdbKeyManager
import io.github.rhythmcache.dioxamine.adb.discovery.AdbServiceType
import io.github.rhythmcache.dioxamine.adb.discovery.DiscoveredAdbDevice
import io.github.rhythmcache.dioxamine.adb.discovery.LocalAdbDetector
import io.github.rhythmcache.dioxamine.adb.discovery.extractDeviceIdentity
import io.github.rhythmcache.dioxamine.adb.discovery.NsdAddressHelper
import io.github.rhythmcache.dioxamine.adb.discovery.NsdResolver
import io.github.rhythmcache.dioxamine.core.AppLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext

/** A candidate wireless-debugging service discovered via mDNS. */
data class PairingPortCandidate(
    val host: String,
    val port: Int,
    val serviceName: String,
    val serviceType: String,
    val deviceId: String,
    val isSelf: Boolean,
)

/** Immutable snapshot of the active pairing session, observed by UI/service/plugins. */
data class AdbPairingSessionState(
    val sessionId: String,
    val inputMethod: String = "notification",
    val status: String, // waiting, pairing, success, failed, cancelled
    val host: String? = null,
    val requestedHost: String? = null,
    val pairingPort: Int? = null,
    val connectPort: Int? = null,
    val pairingCandidates: List<PairingPortCandidate> = emptyList(),
    val connectCandidates: List<PairingPortCandidate> = emptyList(),
    val message: String? = null,
    val errorCode: String? = null,
    val deviceId: String? = null,
    val isSelf: Boolean = true,
    val autoConnect: Boolean = true,
    val connectHost: String? = null,
    val codeReceived: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
) {
    val isTerminal: Boolean get() = status == "success" || status == "failed" || status == "cancelled"
}

data class WirelessStatusSnapshot(
    val supported: Boolean = true,
    val notificationPermission: Boolean = false,
    val wifiIp: String? = null,
    val localhostConnected: Boolean = false,
    val connectPort: Int? = null,
    val pairingPort: Int? = null,
    val sessionActive: Boolean = false,
    val sessionId: String? = null,
)

data class PairingDirectResult(
    val success: Boolean,
    val host: String? = null,
    val port: Int? = null,
    val deviceId: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

private data class PairingInput(
    val code: String,
    val port: Int? = null,
)

/**
 * Application-wide coordinator for wireless-debugging pairing.
 *
 * The user can keep the system pairing dialog open and submit the code from a
 * notification. The controller is independent of the Activity lifecycle so the
 * pairing job survives while Settings is foreground.
 */
object AdbPairingController {
    private const val TAG = "AdbPairingController"
    private const val DEFAULT_TIMEOUT_MS = 120_000L

    private var appContext: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<AdbPairingSessionState?>(null)
    val state: StateFlow<AdbPairingSessionState?> = _state.asStateFlow()
    private val _connectRequest = MutableStateFlow<Pair<String, Int>?>(null)
    val connectRequest: StateFlow<Pair<String, Int>?> = _connectRequest.asStateFlow()

    private var sessionJob: Job? = null
    private val discoveryJobs = ConcurrentHashMap<String, Job>()
    @Volatile
    private var pendingInput: CompletableDeferred<PairingInput>? = null
    @Volatile
    private var pendingCode: String? = null
    @Volatile
    private var pendingPort: Int? = null
    @Volatile
    private var currentSessionId: String? = null
    private var localDiscoveryOverride: Boolean = false
    private var notificationPermissionOverride: Boolean? = null

    /**
     * Test hooks. Production code never calls these; they let JVM tests exercise
     * session input/validation without Android framework classes.
     */
    internal fun configureForTest(notificationPermission: Boolean? = null) {
        notificationPermissionOverride = notificationPermission
    }

    internal fun setLocalDiscoveryOverride(port: Int?) {
        localDiscoveryOverride = port != null
        forcedLocalPort = port
    }

    private var forcedLocalPort: Int? = null

    internal fun resetForTest() {
        cancelSession()
        _state.value = null
        _connectRequest.value = null
        notificationPermissionOverride = null
        localDiscoveryOverride = false
        forcedLocalPort = null
    }

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    private fun requireContext(): Context =
        appContext ?: error("AdbPairingController not initialized")

    fun hasNotificationPermission(): Boolean {
        notificationPermissionOverride?.let { return it }
        val context = appContext ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun currentWifiIp(): String? {
        val context = appContext ?: return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            // Still fall through: an emulator/hotspot may report differently.
        }
        val link = cm.getLinkProperties(network) ?: return null
        return link.linkAddresses
            .mapNotNull { it.address?.hostAddress?.substringBefore('%') }
            .firstOrNull { !it.startsWith("fe80") && it != "127.0.0.1" && it != "::1" }
    }

    private fun localConnectPort(): Int? {
        if (localDiscoveryOverride) return forcedLocalPort
        return LocalAdbDetector.detectTlsPort() ?: LocalAdbDetector.detect()?.port
    }

    fun wirelessStatus(adbDevices: List<WirelessDeviceSnapshot> = emptyList(), activeAdbId: String? = null): WirelessStatusSnapshot {
        val state = _state.value
        val active = state?.takeIf { !it.isTerminal }
        val connected = adbDevices.any { device ->
            device.state == "connected" && (
                device.id.startsWith("127.0.0.1:") || device.id.startsWith("localhost:") ||
                    device.id.startsWith("tls:127.0.0.1:") || device.id.startsWith("tls:localhost:")
                )
        }
        return WirelessStatusSnapshot(
            supported = true,
            notificationPermission = hasNotificationPermission(),
            wifiIp = currentWifiIp(),
            localhostConnected = connected,
            connectPort = active?.connectPort ?: localConnectPort(),
            pairingPort = active?.pairingPort,
            sessionActive = active != null,
            sessionId = active?.sessionId,
        )
    }

    fun getSession(sessionId: String? = null): AdbPairingSessionState? {
        val current = _state.value ?: return null
        if (!sessionId.isNullOrBlank() && current.sessionId != sessionId) return null
        return current
    }

    /** Starts a pairing session. Returns its ID immediately. */
    fun startSession(
        host: String? = null,
        port: Int? = null,
        autoConnect: Boolean = true,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        attachService: Boolean = true,
    ): String {
        val context = requireContext()
        if (!hasNotificationPermission()) {
            throw SecurityException("Notification permission is required for notification pairing input")
        }
        synchronized(this) {
            sessionJob?.cancel()
            discoveryJobs.values.forEach { it.cancel() }
            discoveryJobs.clear()
            pendingInput?.cancel()
        }
        // Loopback addresses describe this device, so treat them as self-pairing:
        // this keeps port selection and connect-target logic on the same code path.
        val isLoopback = host != null && WirelessPairingRules.isLoopbackName(host)
        val normalizedHost = if (isLoopback) null else host?.trim()?.takeIf { it.isNotEmpty() }
        val sessionId = "pair_${UUID.randomUUID().toString().take(8)}"
        val input = CompletableDeferred<PairingInput>()
        pendingInput = input
        pendingCode = null
        pendingPort = null
        currentSessionId = sessionId
        val started = System.currentTimeMillis()
        _state.value = AdbPairingSessionState(
            sessionId = sessionId,
            status = "waiting",
            host = normalizedHost,
            requestedHost = normalizedHost,
            pairingPort = port,
            autoConnect = autoConnect,
            isSelf = normalizedHost == null || isLocalHost(normalizedHost),
            createdAt = started,
        )
        sessionJob = scope.launch {
            runSession(sessionId, input, normalizedHost, port, autoConnect, timeoutMs.coerceIn(10_000L, 600_000L))
        }
        if (attachService) {
            runCatching {
                AdbPairingService.start(context, sessionId)
            }.onFailure { e ->
                AppLogger.w(TAG, "Could not start pairing service: ${e.message}")
                fail(sessionId, "PERMISSION_DENIED", "Could not start pairing service: ${e.message ?: "unknown error"}")
            }
        }
        return sessionId
    }

    /** Test-only session start without Android service/discovery. */
    internal fun startSessionForTest(
        timeoutMs: Long = 120_000L,
        autoConnect: Boolean = false,
    ): String {
        val sessionId = "pair_test_${UUID.randomUUID().toString().take(8)}"
        val input = CompletableDeferred<PairingInput>()
        pendingInput = input
        pendingCode = null
        pendingPort = null
        currentSessionId = sessionId
        _state.value = AdbPairingSessionState(
            sessionId = sessionId,
            status = "waiting",
            autoConnect = autoConnect,
        )
        sessionJob = scope.launch {
            // Only wait for submitted input; no pool/discovery in JVM tests.
            val received = withTimeoutOrNull(timeoutMs) { input.await() } ?: return@launch
            if (_state.value?.sessionId != sessionId) return@launch
            val codeError = if (!WirelessPairingRules.isValidPairingCode(received.code)) "INVALID_ARGUMENT" else null
            if (codeError != null) return@launch
            val port = received.port ?: _state.value?.pairingPort
            if (port == null) {
                fail(sessionId, "INVALID_ARGUMENT", "Pairing port was not detected")
                return@launch
            }
            _state.update { state ->
                if (state == null || state.sessionId != sessionId) state
                else state.copy(
                    status = "success",
                    pairingPort = port,
                    connectPort = null,
                    connectHost = null,
                    finishedAt = System.currentTimeMillis(),
                )
            }
        }
        return sessionId
    }

    fun submitCode(sessionId: String?, code: String, port: Int? = null): Boolean {
        val current = _state.value ?: return false
        if (sessionId != null && current.sessionId != sessionId) return false
        if (current.status != "waiting") return false
        if (!WirelessPairingRules.isValidPairingCode(code)) return false
        if (port != null && !WirelessPairingRules.isValidPort(port)) return false
        pendingCode = code.trim()
        if (port != null) pendingPort = port
        _state.update { state ->
            if (state == null || state.sessionId != current.sessionId || state.isTerminal) state
            else state.copy(
                codeReceived = true,
                pairingPort = if (port != null) port else state.pairingPort,
            )
        }
        // Accept the code even when the port is still being discovered. The
        // session remains "waiting" and tryCompletePendingInput resumes it
        // as soon as mDNS or a later notification port input supplies the port.
        tryCompletePendingInput()
        return true
    }

    /** Supplies the pairing port separately (notification input arrived before discovery). */
    fun submitPort(sessionId: String?, port: Int): Boolean {
        val current = _state.value ?: return false
        if (sessionId != null && current.sessionId != sessionId) return false
        if (current.status != "waiting") return false
        if (!WirelessPairingRules.isValidPort(port)) return false
        pendingPort = port
        _state.update { state ->
            if (state == null || state.sessionId != current.sessionId || state.isTerminal) state
            else state.copy(pairingPort = port)
        }
        tryCompletePendingInput()
        return true
    }

    private fun tryCompletePendingInput(): Boolean {
        val code = pendingCode ?: return false
        val current = _state.value ?: return false
        if (current.status != "waiting") return false
        val port = pendingPort ?: current.pairingPort ?: return false
        val deferred = pendingInput ?: return false
        return deferred.complete(PairingInput(code, port))
    }

    /** Returns the code for the active session if the port is still undetected. */
    fun activeSessionMissingPort(): Boolean {
        val state = _state.value ?: return false
        return state.status == "waiting" && state.pairingPort == null
    }

    suspend fun waitForSession(sessionId: String?, timeoutMs: Long): AdbPairingSessionState? {
        val deadline = System.nanoTime() + timeoutMs.coerceIn(1_000L, 600_000L) * 1_000_000L
        while (System.nanoTime() < deadline) {
            val current = _state.value
            if (current == null || (sessionId != null && current.sessionId != sessionId)) return null
            if (current.isTerminal) return current
            kotlinx.coroutines.delay(100)
        }
        return null
    }

    fun cancelSession(sessionId: String? = null) {
        val current = _state.value ?: return
        if (sessionId != null && current.sessionId != sessionId) return
        if (current.isTerminal) return
        pendingInput?.cancel()
        pendingCode = null
        pendingPort = null
        sessionJob?.cancel()
        discoveryJobs.values.forEach { it.cancel() }
        discoveryJobs.clear()
        _state.update {
            (it ?: current).copy(
                status = "cancelled",
                message = "Cancelled by user",
                errorCode = "CANCELLED",
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    /** Asks the UI/ViewModel to connect to the freshly paired host:port. */
    fun requestConnect(host: String, port: Int) {
        if (port !in 1..65535) return
        _connectRequest.value = host to port
    }

    fun consumeConnectRequest(request: Pair<String, Int>) {
        if (_connectRequest.value == request) _connectRequest.value = null
    }

    fun emitAutoConnectIfNeeded() {
        val state = _state.value ?: return
        if (state.status != "success" || !state.autoConnect) return
        val port = state.connectPort ?: return
        val host = state.connectHost ?: "127.0.0.1"
        requestConnect(host, port)
    }

    fun clearTerminalState() {
        val current = _state.value ?: return
        if (current.isTerminal) _state.value = null
    }

    suspend fun waitForSessionIdle() {
        waitForSession(_state.value?.sessionId, DEFAULT_TIMEOUT_MS)
    }

    /**
     * Runs the pairing handshake with a timeout. When the timeout or a job
     * cancellation fires, the socket is closed so the blocking TLS read returns
     * immediately; without this a cancelled session could still pair in the
     * background for up to the timeout.
     */
    private suspend fun pairWithTimeout(
        host: String,
        port: Int,
        code: String,
        keyProvider: io.github.rhythmcache.adb.AdbKeyProvider,
        timeoutMs: Long,
    ): Result<io.github.rhythmcache.adb.pairing.PairingResult>? =
        withTimeoutOrNull(timeoutMs.coerceIn(1_000L, 60_000L)) {
            val socketRef = AtomicReference<java.net.Socket?>(null)
            val closeHandle = (currentCoroutineContext()[Job] ?: error("Missing coroutine job")).invokeOnCompletion {
                runCatching { socketRef.get()?.close() }
            }
            try {
                AdbClient.pairTls(
                    host = host,
                    port = port,
                    pairingCode = code,
                    keyProvider = keyProvider,
                    onSocketCreated = { socketRef.set(it) },
                )
            } finally {
                closeHandle.dispose()
            }
        }

    /** Direct pairing helper used by plugins and tests. */
    suspend fun pairDirect(
        host: String,
        port: Int,
        code: String,
        timeoutMs: Long = 15_000L,
    ): PairingDirectResult {
        requireContext()
        if (port !in 1..65535) {
            return PairingDirectResult(false, errorCode = "INVALID_ARGUMENT", message = "Invalid pairing port: $port")
        }
        if (code.trim().length != 6 || !code.trim().all { it.isDigit() }) {
            return PairingDirectResult(false, errorCode = "INVALID_ARGUMENT", message = "Pairing code must be 6 digits")
        }
        val manager = AdbKeyManager(requireContext().filesDir)
        val keyProvider = manager.createKeyProvider()
        return try {
            val result = pairWithTimeout(host, port, code.trim(), keyProvider, timeoutMs)
                ?: return PairingDirectResult(false, host, port, errorCode = "TIMEOUT", message = "Pairing timed out")
            result.fold(
                onSuccess = { paired ->
                    val guid = runCatching { PeerInfoBuilder.extractDeviceGuid(paired.peerInfo) }.getOrNull()
                    PairingDirectResult(true, host, port, deviceId = guid)
                },
                onFailure = { e ->
                    PairingDirectResult(
                        false,
                        host,
                        port,
                        errorCode = classifyPairingError(e),
                        message = e.message ?: "Pairing failed",
                    )
                },
            )
        } catch (e: Exception) {
            PairingDirectResult(
                false,
                host,
                port,
                errorCode = if (e is kotlinx.coroutines.CancellationException) "CANCELLED" else classifyPairingError(e),
                message = e.message ?: "Pairing failed",
            )
        }
    }

    suspend fun discoverCandidates(
        timeoutMs: Long = 3_000L,
        includeConnect: Boolean = true,
    ): List<PairingPortCandidate> {
        requireContext()
        val types = if (includeConnect) {
            listOf(AdbServiceType.TLS_PAIRING, AdbServiceType.TLS_CONNECT)
        } else {
            listOf(AdbServiceType.TLS_PAIRING)
        }
        val result = mutableListOf<PairingPortCandidate>()
        coroutineScope {
            types.forEach { type ->
                launch {
                    val found = discoverServices(type, timeoutMs.coerceIn(500L, 15_000L))
                    found.forEach { dev ->
                        val candidate = toCandidate(dev)
                        synchronized(result) { result.add(candidate) }
                    }
                }
            }
            if (includeConnect) launch {
                // Local connect ports are useful even when mDNS cannot see the local interface.
                val localPort = localConnectPort()
                if (localPort != null) {
                    synchronized(result) {
                        result.add(
                            PairingPortCandidate(
                                host = "127.0.0.1",
                                port = localPort,
                                serviceName = "This Device (localhost)",
                                serviceType = AdbServiceType.TCP.serviceType,
                                deviceId = "Localhost",
                                isSelf = true,
                            ),
                        )
                    }
                }
            }
        }
        return result.distinctBy { "${it.serviceType}|${it.host}|${it.port}" }
    }

    private suspend fun runSession(
        sessionId: String,
        input: CompletableDeferred<PairingInput>,
        requestedHost: String?,
        requestedPort: Int?,
        autoConnect: Boolean,
        timeoutMs: Long,
    ) {
        val pairingDiscovery = scope.launch {
            discoverServices(AdbServiceType.TLS_PAIRING, timeoutMs) { found ->
                registerCandidate(sessionId, found)
            }
        }
        discoveryJobs["pairing-$sessionId"] = pairingDiscovery
        var connectDiscovery: Job? = null
        try {
            val received = withTimeoutOrNull(timeoutMs) { input.await() }
            if (received == null) {
                fail(sessionId, "TIMEOUT", "Timed out waiting for the pairing code")
                return
            }
            if (_state.value?.sessionId != sessionId) return

            val port = received.port ?: requestedPort ?: _state.value?.pairingPort
            if (port == null) {
                fail(
                    sessionId,
                    "INVALID_ARGUMENT",
                    "Pairing port was not detected; enter it in the notification port action",
                )
                return
            }

            val currentHost = _state.value?.requestedHost
            val discovered = _state.value?.pairingCandidates.orEmpty().filter { it.isSelf }
            val chosenCandidate = discovered.firstOrNull { it.port == port }
            val hosts = when {
                !currentHost.isNullOrBlank() -> listOf(currentHost)
                chosenCandidate != null -> (listOf(chosenCandidate.host) + "127.0.0.1").distinct()
                discovered.isNotEmpty() -> (discovered.map { it.host } + "127.0.0.1").distinct()
                else -> listOf("127.0.0.1")
            }
            updateSession(sessionId) {
                it.copy(status = "pairing", host = hosts.firstOrNull(), pairingPort = port, message = "Pairing…")
            }

            val manager = AdbKeyManager(requireContext().filesDir)
            val keyProvider = manager.createKeyProvider()
            var lastError: Throwable? = null
            var paired = false
            for (targetHost in hosts) {
                try {
                    val result = pairWithTimeout(
                        host = targetHost,
                        port = port,
                        code = received.code,
                        keyProvider = keyProvider,
                        timeoutMs = 15_000L,
                    )
                    if (result == null) {
                        lastError = java.net.SocketTimeoutException("Pairing timed out")
                        continue
                    }
                    if (result.isSuccess) {
                        val pairingResult = result.getOrNull()
                        val guid = pairingResult?.let { runCatching { PeerInfoBuilder.extractDeviceGuid(it.peerInfo) }.getOrNull() }
                        updateSession(sessionId) {
                            it.copy(host = targetHost, deviceId = guid ?: it.deviceId)
                        }
                        paired = true
                        break
                    }
                    lastError = result.exceptionOrNull() ?: lastError
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }

            if (!paired) {
                fail(
                    sessionId,
                    classifyPairingError(lastError),
                    lastError?.message ?: "Pairing failed",
                )
                return
            }

            // After pairing, scan fresh for _adb-tls-connect._tcp. The device
            // usually starts advertising only after pairing succeeded, so a
            // discovery started at session-start would often already be gone.
            val currentRequestedHost = _state.value?.requestedHost
            val isSelfCtx = currentRequestedHost == null ||
                WirelessPairingRules.isLoopbackName(currentRequestedHost)
            connectDiscovery = scope.launch {
                discoverServices(AdbServiceType.TLS_CONNECT, 4_500L) { found ->
                    registerCandidate(sessionId, found)
                }
            }
            discoveryJobs["connect-$sessionId"] = connectDiscovery

            var connectPort = _state.value?.connectPort
            val connectDeadline = SystemClock.elapsedRealtime() + 4_000L
            while (connectPort == null && SystemClock.elapsedRealtime() < connectDeadline) {
                kotlinx.coroutines.delay(150)
                connectPort = _state.value?.connectPort
            }
            if (isSelfCtx && connectPort == null) {
                // Last resort for self-pairing: reuse the localhost TCP probe.
                val localPort = localConnectPort()
                if (localPort != null) {
                    connectPort = localPort
                    updateSession(sessionId) {
                        it.copy(
                            connectPort = localPort,
                            connectHost = "127.0.0.1",
                            connectCandidates = it.connectCandidates + PairingPortCandidate(
                                host = "127.0.0.1",
                                port = localPort,
                                serviceName = "This Device (localhost)",
                                serviceType = AdbServiceType.TCP.serviceType,
                                deviceId = "Localhost",
                                isSelf = true,
                            ),
                        )
                    }
                }
            }
            connectDiscovery?.cancel()
            val active = _state.value
            val connectHost = when {
                active?.requestedHost != null && !WirelessPairingRules.isLoopbackName(active.requestedHost) ->
                    active.requestedHost
                else -> "127.0.0.1"
            }
            updateSession(sessionId) {
                it.copy(
                    status = "success",
                    connectPort = connectPort,
                    connectHost = connectHost,
                    message = if (connectPort != null) "Paired, connecting…" else "Paired, but the connect port was not detected",
                    finishedAt = System.currentTimeMillis(),
                )
            }
            if (autoConnect && connectPort != null) {
                requestConnect(connectHost, connectPort)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(sessionId, classifyPairingError(e), e.message ?: "Pairing failed")
        } finally {
            pairingDiscovery.cancel()
            connectDiscovery?.cancel()
            discoveryJobs.remove("pairing-$sessionId")
            discoveryJobs.remove("connect-$sessionId")
            // A superseded session's finally block must not wipe the new session's input.
            if (currentSessionId == sessionId) {
                pendingCode = null
                pendingPort = null
            }
        }
    }

    private suspend fun discoverServices(
        type: AdbServiceType,
        timeoutMs: Long,
        onFound: (DiscoveredAdbDevice) -> Unit = {},
    ): List<DiscoveredAdbDevice> = coroutineScope {
        val context = requireContext()
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@coroutineScope emptyList()
        val results = mutableListOf<DiscoveredAdbDevice>()
        val seen = ConcurrentHashMap.newKeySet<String>()
        val channel = Channel<DiscoveredAdbDevice>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName ?: return
                val key = "$name|${type.serviceType}"
                if (!seen.add(key)) return
                NsdResolver.resolve(
                    nsdManager = nsdManager,
                    serviceInfo = serviceInfo,
                    onResolved = { resolved ->
                        val hosts = NsdAddressHelper.pickHosts(resolved)
                        hosts.forEach { host ->
                            val device = DiscoveredAdbDevice(
                                serviceName = resolved.serviceName ?: name,
                                host = host,
                                port = resolved.port,
                                type = type,
                                deviceId = extractDeviceIdentity(resolved.serviceName ?: name),
                            )
                            channel.trySend(device)
                        }
                    },
                    onFailed = { code -> AppLogger.w(TAG, "Resolve failed for $name: $code") },
                )
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLogger.w(TAG, "Discovery start failed for $serviceType: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        val started = runCatching {
            nsdManager.discoverServices(type.serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }.isSuccess
        try {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs.coerceIn(500L, 600_000L)
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val device = withTimeoutOrNull(remaining) { channel.receive() } ?: break
                if (results.none { "${it.host}:${it.port}" == "${device.host}:${device.port}" }) {
                    results += device
                }
                onFound(device)
            }
        } finally {
            if (started) runCatching { nsdManager.stopServiceDiscovery(listener) }
            channel.close()
        }
        results
    }

    private fun registerCandidate(sessionId: String, device: DiscoveredAdbDevice) {
        val candidate = toCandidate(device)
        _state.update { current ->
            if (current == null || current.sessionId != sessionId || current.isTerminal) return@update current
            if (device.type == AdbServiceType.TLS_PAIRING) {
                val candidates = (current.pairingCandidates + candidate).distinctBy { "${it.host}:${it.port}" }
                val endpoints = candidates.map { it.toWirelessEndpoint() }
                val chosen = if (current.requestedHost == null) {
                    WirelessPairingRules.pickSelfEndpoint(endpoints, WirelessPairingRules.PAIRING_SERVICE)
                } else {
                    WirelessPairingRules.pickEndpointForHost(
                        endpoints,
                        WirelessPairingRules.PAIRING_SERVICE,
                        current.requestedHost,
                        current.pairingPort,
                    )
                }
                val nextPort = current.pairingPort ?: chosen?.port
                val nextHost = current.host ?: chosen?.host
                current.copy(
                    pairingCandidates = candidates,
                    pairingPort = nextPort,
                    host = nextHost,
                )
            } else {
                val candidates = (current.connectCandidates + candidate).distinctBy { "${it.host}:${it.port}" }
                val endpoints = candidates.map { it.toWirelessEndpoint() }
                val chosenConnectPort = WirelessPairingRules.selectConnectPort(
                    endpoints = endpoints,
                    requestedHost = current.requestedHost,
                )
                val nextConnectPort = current.connectPort ?: chosenConnectPort
                val nextConnectHost = current.connectHost ?: when {
                    current.requestedHost != null && !WirelessPairingRules.isLoopbackName(current.requestedHost) ->
                        current.requestedHost
                    else -> "127.0.0.1"
                }
                current.copy(
                    connectCandidates = candidates,
                    connectPort = nextConnectPort,
                    connectHost = nextConnectHost,
                )
            }
        }
        // Safe to resume the session outside of the StateFlow update block.
        if (_state.value?.sessionId == sessionId) {
            tryCompletePendingInput()
        }
    }

    private fun PairingPortCandidate.toWirelessEndpoint(): WirelessEndpoint =
        WirelessEndpoint(
            host = host,
            port = port,
            isSelf = isSelf,
            serviceType = serviceType,
        )

    private fun toCandidate(device: DiscoveredAdbDevice): PairingPortCandidate =
        PairingPortCandidate(
            host = device.host,
            port = device.port,
            serviceName = device.serviceName,
            serviceType = device.type.serviceType,
            deviceId = device.deviceId,
            isSelf = isLocalHost(device.host),
        )

    private fun isLocalHost(host: String): Boolean {
        if (host == "127.0.0.1" || host == "localhost" || host == "::1") return true
        val normalized = host.substringBefore('%')
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { iface ->
                iface.inetAddresses.toList().any { address ->
                    address.hostAddress?.substringBefore('%') == normalized
                }
            }
        }.getOrDefault(false)
    }

    private fun updateSession(
        sessionId: String,
        transform: (AdbPairingSessionState) -> AdbPairingSessionState,
    ) {
        _state.update { current ->
            if (current == null || current.sessionId != sessionId || current.isTerminal) current
            else transform(current)
        }
    }

    private fun fail(sessionId: String, code: String, message: String) {
        if (currentSessionId == sessionId) {
            pendingCode = null
            pendingPort = null
        }
        _state.update { current ->
            if (current == null || current.sessionId != sessionId || current.isTerminal) current
            else current.copy(
                status = "failed",
                errorCode = code,
                message = message,
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    private fun classifyPairingError(e: Throwable?): String {
        if (e == null) return "PAIR_FAILED"
        if (e is java.net.SocketException || e is java.net.ConnectException) return "PORT_CLOSED"
        if (e is java.net.SocketTimeoutException) return "TIMEOUT"
        val msg = e.message.orEmpty().lowercase()
        return when {
            msg.contains("timeout") || msg.contains("timed out") -> "TIMEOUT"
            msg.contains("wrong pairing code") || msg.contains("decrypt") -> "PAIR_CODE_REJECTED"
            msg.contains("refused") || msg.contains("connect") -> "PORT_CLOSED"
            else -> "PAIR_FAILED"
        }
    }
}

/** Minimal ADB device snapshot used by the controller status. */
data class WirelessDeviceSnapshot(
    val id: String,
    val state: String,
)

/** Discovery result returned to plugins and UI. */
data class WirelessDiscoveryResult(
    val pairingCandidates: List<PairingPortCandidate> = emptyList(),
    val connectCandidates: List<PairingPortCandidate> = emptyList(),
    val pairingPort: Int? = null,
    val connectPort: Int? = null,
)
