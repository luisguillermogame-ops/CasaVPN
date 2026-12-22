package com.example.casavpn.bridge

import android.util.Log
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class RemoteSocketMux(
    private val sendFrame: (ByteArray) -> Unit
) {
    private val tag = "RemoteSocketMux"
    private val pool = Executors.newCachedThreadPool()
    private val sockets = ConcurrentHashMap<Int, Socket>()

    fun onFrame(bytes: ByteArray) {
        try {
            val frame = FrameCodec.decode(bytes) ?: return
            when (frame.type) {
                FrameType.CONNECT -> handleConnect(frame.streamId, String(frame.payload))
                FrameType.DATA -> handleData(frame.streamId, frame.payload)
                FrameType.CLOSE -> closeStream(frame.streamId)
                FrameType.UDP -> handleUdp(frame.streamId, frame.payload)
            }
        } catch (t: Throwable) {
            Log.e(tag, "onFrame error: ${t.message}")
        }
    }

    private fun handleConnect(streamId: Int, hostPort: String) {
        try {
            pool.execute {
                try {
                    val idx = hostPort.lastIndexOf(':')
                    if (idx <= 0) {
                        sendFrame(FrameCodec.encode(Frame(FrameType.CONNECT_ERR, streamId, ByteArray(0))))
                        return@execute
                    }
                    val host = hostPort.substring(0, idx)
                    val port = hostPort.substring(idx + 1).toInt()
                    val socket = Socket()
                    socket.tcpNoDelay = true
                    socket.connect(InetSocketAddress(host, port), 8000)
                    sockets[streamId] = socket
                    sendFrame(FrameCodec.encode(Frame(FrameType.CONNECT_OK, streamId, ByteArray(0))))
                    readFromSocket(streamId, socket.getInputStream())
                } catch (t: Throwable) {
                    Log.e(tag, "CONNECT falló $hostPort: ${t.message}")
                    try {
                        sendFrame(FrameCodec.encode(Frame(FrameType.CONNECT_ERR, streamId, ByteArray(0))))
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    private fun handleData(streamId: Int, payload: ByteArray) {
        val s = sockets[streamId] ?: return
        try {
            pool.execute {
                try {
                    s.getOutputStream().write(payload)
                    s.getOutputStream().flush()
                } catch (_: Throwable) {
                    closeStream(streamId)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun readFromSocket(streamId: Int, input: InputStream) {
        try {
            pool.execute {
                val buffer = ByteArray(1400)
                try {
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        val data = buffer.copyOf(read)
                        sendFrame(FrameCodec.encode(Frame(FrameType.DATA, streamId, data)))
                    }
                } catch (_: Throwable) {
                } finally {
                    try {
                        sendFrame(FrameCodec.encode(Frame(FrameType.CLOSE, streamId, ByteArray(0))))
                    } catch (_: Throwable) {}
                    closeStream(streamId)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun closeStream(streamId: Int) {
        sockets.remove(streamId)?.let {
            try { it.close() } catch (_: Throwable) {}
        }
    }

    private fun handleUdp(clientPort: Int, payload: ByteArray) {
        val (host, port, data) = FrameCodec.decodeUdp(payload) ?: return
        try {
            pool.execute {
                var ds: DatagramSocket? = null
                try {
                    ds = DatagramSocket()
                    ds.soTimeout = 5000
                    val addr = InetAddress.getByName(host)
                    ds.send(DatagramPacket(data, data.size, addr, port))
                    val buf = ByteArray(65535)
                    val packet = DatagramPacket(buf, buf.size)
                    ds.receive(packet)
                    val reply = FrameCodec.encodeUdp(
                        packet.address.hostAddress ?: "0.0.0.0",
                        packet.port,
                        packet.data.copyOf(packet.length)
                    )
                    sendFrame(FrameCodec.encode(Frame(FrameType.UDP, clientPort, reply)))
                } catch (_: Throwable) {
                } finally {
                    try { ds?.close() } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    fun stop() {
        try {
            sockets.values.forEach { try { it.close() } catch (_: Throwable) {} }
        } catch (_: Throwable) {}
        sockets.clear()
        try { pool.shutdownNow() } catch (_: Throwable) {}
    }
}
