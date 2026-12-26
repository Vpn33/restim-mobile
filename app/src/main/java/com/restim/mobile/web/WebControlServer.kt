package com.restim.mobile.web

import android.util.Log
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.funscript.Funscript
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

/**
 * 兼容 howl-faptap 的局域网 Web 控制接口（端口 4696，避免与 howl 的 4695 冲突）：
 * - POST /load_funscript  { "title": "...", "funscript": "<json string>" }
 * - POST /start_player    { "from": seconds }
 * - POST /stop_player     {}
 * - POST /seek            { "position": seconds }
 */
class WebControlServer(
    private val engine: RestimEngine,
    val port: Int = DEFAULT_PORT,
) {
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    var isRunning: Boolean = false
        private set

    fun start() {
        if (isRunning) return
        val socket = try {
            ServerSocket(port)
        } catch (e: Exception) {
            Log.e(TAG, "failed to bind port $port: ${e.message}")
            return
        }
        serverSocket = socket
        isRunning = true
        Thread({
            Log.i(TAG, "web control server listening on port $port")
            while (isRunning) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    if (isRunning) Log.w(TAG, "accept failed: ${e.message}")
                    break
                }
                Thread({ handleClient(client) }, "restim-web-client").apply {
                    isDaemon = true
                    start()
                }
            }
        }, "restim-web-server").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 5000
                val input = s.getInputStream()
                val output = s.getOutputStream()
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] =
                            line.substring(colon + 1).trim()
                    }
                }
                val origin = headers["origin"]
                val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                if (contentLength > MAX_BODY_BYTES) {
                    sendJson(s, output, 413, errorJson("request body too large"), origin)
                    return
                }
                val bodyBytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(bodyBytes, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                val body = if (read == contentLength) String(bodyBytes, Charsets.UTF_8) else ""

                when {
                    method == "OPTIONS" -> sendRaw(s, output, 204, "No Content", "", origin)
                    method == "GET" && (path == "/" || path == "/health" || path == "/status") -> {
                        val json = JSONObject()
                            .put("success", true)
                            .put("service", "restim")
                            .put("port", port)
                        sendJson(s, output, 200, json.toString(), origin)
                    }
                    method == "POST" && path == "/load_funscript" -> {
                        val response = handleLoadFunscript(body)
                        sendJson(s, output, response.first, response.second, origin)
                    }
                    method == "POST" && path == "/start_player" -> {
                        handleStartPlayer(body)
                        sendJson(s, output, 200, okJson(), origin)
                    }
                    method == "POST" && path == "/stop_player" -> {
                        engine.pauseFunscript()
                        Log.i(TAG, "POST /stop_player")
                        sendJson(s, output, 200, okJson(), origin)
                    }
                    method == "POST" && path == "/seek" -> {
                        val response = handleSeek(body)
                        sendJson(s, output, response.first, response.second, origin)
                    }
                    else -> sendJson(s, output, 404, errorJson("not found"), origin)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "request handling failed: ${e.message}")
        }
    }

    private fun handleLoadFunscript(body: String): Pair<Int, String> {
        return try {
            val obj = JSONObject(body)
            val title = obj.optString("title", "funscript").ifBlank { "funscript" }
            val raw = obj.opt("funscript")
            val content = when (raw) {
                is String -> raw
                is JSONObject -> raw.toString()
                else -> null
            }
            if (content.isNullOrBlank()) {
                return 400 to errorJson("missing funscript")
            }
            val script = try {
                Funscript.parse(content)
            } catch (e: Exception) {
                return 400 to errorJson("invalid funscript: ${e.message}")
            }
            engine.loadRemoteFunscript(title, script)
            Log.i(TAG, "POST /load_funscript title='$title' points=${script.pointCount}")
            200 to okJson()
        } catch (e: Exception) {
            400 to errorJson("invalid json: ${e.message}")
        }
    }

    private fun handleStartPlayer(body: String) {
        var from = 0.0
        if (body.isNotBlank()) {
            try {
                val obj = JSONObject(body)
                val raw = obj.optDouble("from", 0.0)
                if (raw.isFinite() && raw > 0.0) from = raw
            } catch (_: Exception) {
            }
        }
        engine.seekFunscript(from)
        engine.playFunscript()
        Log.i(TAG, "POST /start_player from=$from")
    }

    private fun handleSeek(body: String): Pair<Int, String> {
        return try {
            val obj = JSONObject(body)
            val pos = obj.optDouble("position", Double.NaN)
            if (!pos.isFinite() || pos < 0.0) {
                return 400 to errorJson("invalid position")
            }
            engine.seekFunscript(pos)
            Log.i(TAG, "POST /seek position=$pos")
            200 to okJson()
        } catch (e: Exception) {
            400 to errorJson("invalid json: ${e.message}")
        }
    }

    private fun okJson(): String = JSONObject().put("success", true).toString()

    private fun errorJson(message: String): String =
        JSONObject().put("success", false).put("error", message).toString()

    private fun sendJson(socket: Socket, out: java.io.OutputStream, status: Int, json: String, origin: String?) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "OK"
        }
        sendRaw(socket, out, status, reason, json, origin)
    }

    private fun sendRaw(
        socket: Socket,
        out: java.io.OutputStream,
        status: Int,
        reason: String,
        body: String,
        origin: String?,
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val allowOrigin = origin ?: "*"
        val headers = StringBuilder()
        headers.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        headers.append("Content-Type: application/json; charset=utf-8\r\n")
        headers.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        headers.append("Access-Control-Allow-Origin: ").append(allowOrigin).append("\r\n")
        if (origin != null) {
            headers.append("Access-Control-Allow-Credentials: true\r\n")
        }
        headers.append("Access-Control-Allow-Methods: POST, GET, OPTIONS\r\n")
        headers.append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
        headers.append("Access-Control-Max-Age: 86400\r\n")
        headers.append("Vary: Origin\r\n")
        headers.append("Connection: close\r\n\r\n")
        out.write(headers.toString().toByteArray(Charsets.UTF_8))
        if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16384) break
        }
        return buf.toString("UTF-8")
    }

    companion object {
        private const val TAG = "WebControlServer"
        /** 端口 4695 被 howl 占用，restim app 使用 4696。 */
        const val DEFAULT_PORT = 4696
        private const val MAX_BODY_BYTES = 20 * 1024 * 1024

        /** 获取当前局域网 IPv4 地址对应的 Web 接口地址，用于界面提示。 */
        fun localAddresses(port: Int = DEFAULT_PORT): List<String> {
            val result = ArrayList<String>()
            try {
                val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (addr in Collections.list(iface.inetAddresses)) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val url = "http://${addr.hostAddress}:$port"
                            if (url !in result) result.add(url)
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return result
        }
    }
}
