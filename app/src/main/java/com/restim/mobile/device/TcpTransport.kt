package com.restim.mobile.device

import android.os.Handler
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** TCP 传输（FOC-Stim WiFi 模式，端口 55533）。 */
class TcpTransport(
    private val host: String,
    private val port: Int,
    private val handler: Handler,
) : DeviceTransport {
    private val TAG = "TcpTransport"
    override var listener: DeviceTransport.Listener? = null

    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var stopped = false

    override fun start() {
        stopped = false
        Thread({
            var s: Socket? = null
            try {
                s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(host, port), 3000)
                Log.i(TAG, "connected to $host:$port")
                val connectedSocket = s
                handler.post {
                    if (stopped) {
                        try {
                            connectedSocket.close()
                        } catch (_: Exception) {
                        }
                        return@post
                    }
                    socket = connectedSocket
                    listener?.onConnected()
                }
                val input = s.getInputStream()
                val buf = ByteArray(256)
                while (!stopped) {
                    val n = try {
                        input.read(buf)
                    } catch (_: IOException) {
                        -1
                    }
                    if (n < 0) break
                    val chunk = buf.copyOf(n)
                    handler.post { if (!stopped) listener?.onBytes(chunk) }
                }
                if (!stopped) {
                    Log.w(TAG, "connection closed by peer")
                    handler.post { if (!stopped) listener?.onClosed("connection closed") }
                }
            } catch (e: Exception) {
                try {
                    s?.close()
                } catch (_: Exception) {
                }
                if (!stopped) {
                    val reason = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "connect failed: $reason")
                    handler.post { if (!stopped) listener?.onClosed(reason) }
                }
            }
        }, "focstim-tcp").start()
    }

    override fun send(frame: ByteArray): Boolean {
        val s = socket ?: return false
        if (s.isClosed) return false
        return try {
            val out = s.getOutputStream()
            out.write(frame)
            out.flush()
            true
        } catch (e: IOException) {
            Log.w(TAG, "write failed: ${e.message}")
            if (!stopped) {
                handler.post { if (!stopped) listener?.onClosed(e.message ?: "write failed") }
            }
            false
        }
    }

    override fun stop() {
        stopped = true
        val s = socket
        socket = null
        try {
            s?.close()
        } catch (_: Exception) {
        }
    }
}
