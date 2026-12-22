package com.example.casavpn.bridge

import android.util.Log
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

class LocalSocks5Server(
    private val sendFrame: (ByteArray) -> Unit
) {
    private val tag = "LocalSocks5"
    private val pool = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
    private val streamSeq = AtomicInteger(1)
    @Volatile
    var port: Int = 0
        private set

    fun start(): Int {
        try {
            val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            port = ss.localPort
            pool.execute {
                while (!ss.isClosed) {
                    try {
                        val client = ss.accept()
                        pool.execute { handleClient(client) }
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(tag, "start error: ${t.message}")
        }
        return port
    }

    fun onFrame(bytes: ByteArray) {
        try {
            val frame = FrameCodec.decode(bytes) ?: return
            when (frame.type) {
                FrameType.CONNECT_OK, FrameType.CONNECT_ERR -> {
                    pending.remove(frame.streamId)?.complete(frame.type == FrameType.CONNECT_OK)
                }
                FrameType.DATA -> {
                    // El túnel devuelve datos al cliente SOCKS5 mediante flujos abiertos
                    val out = clientOutputs[frame.streamId]
                    if (out != null) {
                        try {
                            out.write(frame.payload)
                            out.flush()
                        } catch (_: Throwable) {
                            clientOutputs.remove(frame.streamId)
                        }
                    }
                }
                FrameType.CLOSE -> {
                    clientOutputs.remove(frame.streamId)?.let {
                        try { it.close() } catch (_: Throwable) {}
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(tag, "onFrame error: ${t.message}")
        }
    }

    private val clientOutputs = ConcurrentHashMap<Int, java.io.OutputStream>()

    private fun handleClient(client: Socket) {
        try {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val ver = input.readUnsignedByte()
            val nMethods = input.readUnsignedByte()
            input.readFully(ByteArray(nMethods))
            if (ver != 5) { client.close(); return }
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()

            val reqVer = input.readUnsignedByte()
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte()
            val atyp = input.readUnsignedByte()
            val host = when (atyp) {
                0x01 -> {
                    val b = ByteArray(4); input.readFully(b)
                    InetAddress.getByAddress(b).hostAddress ?: ""
                }
                0x03 -> {
                    val len = input.readUnsignedByte()
                    val b = ByteArray(len); input.readFully(b)
                    String(b, Charsets.UTF_8)
                }
                0x04 -> {
                    val b = ByteArray(16); input.readFully(b)
                    InetAddress.getByAddress(b).hostAddress ?: ""
                }
                else -> { client.close(); return }
            }
            val destPort = input.readUnsignedShort()

            if (reqVer != 5 || cmd != 0x01) {
                output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                client.close()
                return
            }

            val streamId = streamSeq.getAndIncrement()
            val deferred = CompletableDeferred<Boolean>()
            pending[streamId] = deferred
            sendFrame(FrameCodec.encode(Frame(FrameType.CONNECT, streamId, "$host:$destPort".toByteArray())))

            val ok = kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(10_000) { deferred.await() } ?: false
            }
            if (!ok) {
                output.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                client.close()
                return
            }

            output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            output.flush()
            clientOutputs[streamId] = output

            val buf = ByteArray(7000)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                sendFrame(FrameCodec.encode(Frame(FrameType.DATA, streamId, buf.copyOf(read))))
            }
        } catch (_: Throwable) {
        } finally {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    fun stop() {
        try { serverSocket?.close() } catch (_: Throwable) {}
        try { clientOutputs.values.forEach { it.close() } } catch (_: Throwable) {}
        clientOutputs.clear()
        try { pool.shutdownNow() } catch (_: Throwable) {}
    }
}
