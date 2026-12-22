package com.example.casavpn.bridge

import java.nio.ByteBuffer

object FrameType {
    const val CONNECT = 1
    const val CONNECT_OK = 2
    const val CONNECT_ERR = 3
    const val DATA = 4
    const val CLOSE = 5
    const val UDP = 6
}

data class Frame(val type: Int, val streamId: Int, val payload: ByteArray)

object FrameCodec {
    private const val HEADER_SIZE = 7 // type(1) + streamId(4) + len(2)

    fun encode(frame: Frame): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + frame.payload.size)
        buf.put(frame.type.toByte())
        buf.putInt(frame.streamId)
        buf.putShort(frame.payload.size.toShort())
        buf.put(frame.payload)
        return buf.array()
    }

    fun decode(data: ByteArray): Frame? {
        if (data.size < HEADER_SIZE) return null
        val buf = ByteBuffer.wrap(data)
        val type = buf.get().toInt()
        val streamId = buf.int
        val len = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < len) return null
        val payload = ByteArray(len)
        buf.get(payload)
        return Frame(type, streamId, payload)
    }

    fun encodeUdp(host: String, port: Int, payload: ByteArray): ByteArray {
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(2 + hostBytes.size + 2 + payload.size)
        buf.putShort(hostBytes.size.toShort())
        buf.put(hostBytes)
        buf.putShort(port.toShort())
        buf.put(payload)
        return buf.array()
    }

    fun decodeUdp(payload: ByteArray): Triple<String, Int, ByteArray>? {
        if (payload.size < 4) return null
        val buf = ByteBuffer.wrap(payload)
        val hostLen = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < hostLen + 2) return null
        val hostBytes = ByteArray(hostLen)
        buf.get(hostBytes)
        val port = buf.short.toInt() and 0xFFFF
        val data = ByteArray(buf.remaining())
        buf.get(data)
        return Triple(String(hostBytes, Charsets.UTF_8), port, data)
    }
}
