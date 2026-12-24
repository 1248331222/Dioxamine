package io.github.rhythmcache.dioxamine.dsh

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Minimal HTTP/1.1 server for DSH Go. It intentionally supports only the tiny
 * contract we expose: /ping, POST /jobs and GET /jobs/{id}. No TLS, keep-alive
 * or chunked transfer is needed on loopback.
 */
class DshHttpServer(
    private val token: String,
    private val jobs: DshJobQueue,
) {
    private val executor = Executors.newFixedThreadPool(4)
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var lastActivityMs: Long = System.currentTimeMillis()
        private set

    val port: Int get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        serverSocket = socket
        Thread({
            while (!socket.isClosed) {
                val client =
                    try {
                        socket.accept()
                    } catch (_: Exception) {
                        break
                    }
                executor.execute { handle(client) }
            }
        }, "dsh-http-accept").start()
        return socket.localPort
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor.shutdownNow()
        runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    fun isIdle(
        nowMs: Long,
        idleMs: Long,
    ): Boolean = !jobs.hasActiveJobs() && nowMs - lastActivityMs >= idleMs

    private fun handle(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 15_000
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ", limit = 3)
            if (parts.size < 2) {
                writeResponse(client.getOutputStream(), 400, error("Bad request line"))
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength > MAX_BODY_BYTES) {
                writeResponse(client.getOutputStream(), 413, error("Request body too large"))
                return
            }
            val body = if (contentLength > 0) readBytes(input, contentLength) else ByteArray(0)

            val query = target.substringAfter('?', "")
            val path = target.substringBefore('?')
            lastActivityMs = System.currentTimeMillis()

            if (!tokenMatches(query)) {
                writeResponse(client.getOutputStream(), 403, error("Invalid token"))
                return
            }

            when {
                method == "GET" && path == "/ping" -> {
                    writeResponse(client.getOutputStream(), 200, buildJsonObject { put("ok", true) }.toString())
                }
                method == "POST" && path == "/jobs" -> {
                    try {
                        val jobId = jobs.submit(String(body, StandardCharsets.UTF_8))
                        writeResponse(client.getOutputStream(), 200, buildJsonObject { put("jobId", jobId) }.toString())
                    } catch (e: DioxException) {
                        writeResponse(client.getOutputStream(), 400, error(e.message ?: "Invalid job"))
                    }
                }
                method == "GET" && path.startsWith("/jobs/") -> {
                    val id = path.removePrefix("/jobs/")
                    val job = jobs.get(id)
                    if (job == null) {
                        writeResponse(client.getOutputStream(), 404, error("Unknown job"))
                    } else {
                        writeResponse(client.getOutputStream(), 200, job.toJson().toString())
                    }
                }
                else -> writeResponse(client.getOutputStream(), 404, error("Not found"))
            }
        }
    }

    private fun tokenMatches(query: String): Boolean {
        val supplied = parseQuery(query)["token"] ?: return false
        val expected = token.toByteArray(StandardCharsets.UTF_8)
        val actual = supplied.toByteArray(StandardCharsets.UTF_8)
        return expected.size == actual.size && MessageDigest.isEqual(expected, actual)
    }

    private fun parseQuery(query: String): Map<String, String> =
        query
            .split('&')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else URLDecoder.decode(part.substring(0, idx), "UTF-8") to
                    URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            }.toMap()

    private fun error(message: String): String =
        buildJsonObject {
            put("ok", false)
            put("error", message)
        }.toString()

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        body: String,
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val reason =
            when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                403 -> "Forbidden"
                404 -> "Not Found"
                413 -> "Payload Too Large"
                else -> "Error"
            }
        val header =
            "HTTP/1.1 $status $reason\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        var last = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            if (b == '\n'.code) {
                var text = buffer.toString("UTF-8")
                if (text.endsWith("\r")) text = text.dropLast(1)
                return text
            }
            buffer.write(b)
            last = b
        }
    }

    private fun readBytes(
        input: InputStream,
        count: Int,
    ): ByteArray {
        val bytes = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(bytes, read, count - read)
            if (n < 0) break
            read += n
        }
        return bytes.copyOf(read)
    }

    companion object {
        private const val MAX_BODY_BYTES = 1024 * 1024
    }
}
