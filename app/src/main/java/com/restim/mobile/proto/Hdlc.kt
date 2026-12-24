package com.restim.mobile.proto

/**
 * 原版 device/focstim/hdlc.py 的移植：
 * 帧边界 0x7E，转义 0x7D，转义字节与 0x20 异或，CRC16/X25 小端序放在帧尾。
 */
class Hdlc(private val maxLen: Int = 1024) {
    private var escapeNext = false
    private var state = STATE_WAITING_FOR_FRAME_MARKER
    private val pending = ArrayList<Byte>()

    companion object {
        const val FRAME_BOUNDARY_MARKER = 0x7E
        const val ESCAPE_MARKER = 0x7D
        const val STATE_WAITING_FOR_FRAME_MARKER = 0
        const val STATE_CONSUMING_PAYLOAD = 1

        /** CRC-16/X-25：poly=0x1021(reflected 0x8408), init=0xFFFF, refin/refout=true, xorout=0xFFFF。 */
        fun crc16X25(data: ByteArray, length: Int = data.size): Int {
            var crc = 0xFFFF
            for (idx in 0 until length) {
                crc = crc xor (data[idx].toInt() and 0xFF)
                repeat(8) {
                    crc = if (crc and 1 != 0) {
                        (crc ushr 1) xor 0x8408
                    } else {
                        crc ushr 1
                    }
                }
            }
            return (crc xor 0xFFFF) and 0xFFFF
        }

        /** 编码 payload（不含转义），返回完整帧字节。 */
        fun encode(payload: ByteArray): ByteArray {
            require(payload.size <= 65536) { "Maximum length of payload is 65536" }
            val crc = crc16X25(payload)
            val out = ArrayList<Byte>(payload.size + 8)
            out.add(FRAME_BOUNDARY_MARKER.toByte())

            fun escapeAndAppend(bytes: ByteArray) {
                for (b in bytes) {
                    val c = b.toInt() and 0xFF
                    if (c == FRAME_BOUNDARY_MARKER || c == ESCAPE_MARKER) {
                        out.add(ESCAPE_MARKER.toByte())
                        out.add((c xor 0x20).toByte())
                    } else {
                        out.add(b)
                    }
                }
            }

            escapeAndAppend(payload)
            escapeAndAppend(
                byteArrayOf(
                    (crc and 0xFF).toByte(),
                    ((crc ushr 8) and 0xFF).toByte(),
                )
            )
            out.add(FRAME_BOUNDARY_MARKER.toByte())
            return out.toByteArray()
        }
    }

    fun parse(data: ByteArray): List<ByteArray> {
        val resultingFrames = ArrayList<ByteArray>()
        for (bb in data) {
            val c = bb.toInt() and 0xFF
            when (c) {
                FRAME_BOUNDARY_MARKER -> {
                    if (pending.size >= 2) {
                        val payloadSize = pending.size - 2
                        val payload = ByteArray(payloadSize)
                        for (i in 0 until payloadSize) payload[i] = pending[i]
                        val computedCrc = crc16X25(payload)
                        val packetCrc = (pending[payloadSize].toInt() and 0xFF) or
                            ((pending[payloadSize + 1].toInt() and 0xFF) shl 8)
                        if (computedCrc == packetCrc) {
                            resultingFrames.add(payload)
                        }
                    }
                    reset()
                }
                ESCAPE_MARKER -> escapeNext = true
                else -> {
                    var v = c
                    if (escapeNext) {
                        v = c xor (1 shl 5)
                        escapeNext = false
                    }
                    if (state == STATE_CONSUMING_PAYLOAD) {
                        pending.add(v.toByte())
                    }
                    if (pending.size > maxLen) {
                        overrun()
                    }
                }
            }
        }
        return resultingFrames
    }

    private fun reset() {
        escapeNext = false
        pending.clear()
        state = STATE_CONSUMING_PAYLOAD
    }

    private fun overrun() {
        escapeNext = false
        pending.clear()
        state = STATE_WAITING_FOR_FRAME_MARKER
    }
}
