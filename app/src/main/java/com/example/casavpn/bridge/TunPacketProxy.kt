package com.example.casavpn.bridge

import android.util.Log
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class TunPacketProxy(
    tunFd: FileDescriptor,
    private val sendFrame: (ByteArray) -> Unit
) {
    private val tag = "TunPacketProxy"
    private val pool = Executors.newCachedThreadPool()
    private val streamSeq = AtomicInteger(1)
    private val streams = ConcurrentHashMap<String, TcpState>()
    @Volatile
    private var running = true

    private val clientIp = byteArrayOf(10, 0, 0, 2)

    private data class TcpState(
        val streamId: Int,
        val destIp: ByteArray,
        val destPort: Int,
        val clientPort: Int,
        var clientSeq: Int,
        var serverSeq: Int,
        var ackNum: Int
    )

    private val input = FileInputStream(tunFd)
    private val output = FileOutputStream(tunFd)

    fun start() {
        pool.execute { readLoop() }
    }

    private fun readLoop() {
        val buffer = ByteArray(1500)
        try {
            while (running) {
                val len = input.read(buffer)
                if (len <= 0) continue
                val pkt = buffer.copyOf(len)
                handleIpPacket(pkt)
            }
        } catch (e: Exception) {
            Log.e(tag, "readLoop error: ${e.message}")
        }
    }

    fun onFrame(bytes: ByteArray) {
        try {
            val frame = FrameCodec.decode(bytes) ?: return
            when (frame.type) {
                FrameType.DATA -> {
                    val st = streams.values.firstOrNull { it.streamId == frame.streamId } ?: return
                    writeTcpDataToTun(st, frame.payload)
                }
                FrameType.CONNECT_OK -> {
                    streams.values.firstOrNull { it.streamId == frame.streamId }?.let {
                        sendTcpControl(it, flags = 0x12) // SYN + ACK
                        it.serverSeq += 1
                    }
                }
                FrameType.CONNECT_ERR -> {
                    streams.values.firstOrNull { it.streamId == frame.streamId }?.let {
                        sendTcpControl(it, flags = 0x14) // RST + ACK
                        streams.values.remove(it)
                    }
                }
                FrameType.CLOSE -> {
                    val st = streams.values.firstOrNull { it.streamId == frame.streamId } ?: return
                    sendTcpControl(st, flags = 0x11) // FIN + ACK
                    streams.values.remove(st)
                }
                FrameType.UDP -> {
                    val clientPort = frame.streamId
                    val (host, port, data) = FrameCodec.decodeUdp(frame.payload) ?: return
                    writeUdpToTun(host, port, clientPort, data)
                }
            }
        } catch (t: Throwable) {
            Log.e(tag, "onFrame error: ${t.message}")
        }
    }

    private fun handleIpPacket(pkt: ByteArray) {
        if (pkt.size < 20) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (pkt.size < ihl) return
        val proto = pkt[9].toInt() and 0xFF
        val dstIp = pkt.copyOfRange(16, 20)
        val totalLen = ((pkt[2].toInt() and 0xFF) shl 8) or (pkt[3].toInt() and 0xFF)
        val payloadEnd = minOf(totalLen, pkt.size)

        when (proto) {
            6 -> handleTcp(pkt, ihl, payloadEnd, dstIp)
            17 -> handleUdp(pkt, ihl, payloadEnd, dstIp)
        }
    }

    private fun handleTcp(pkt: ByteArray, ihl: Int, end: Int, dstIp: ByteArray) {
        if (end < ihl + 20) return
        val srcPort = ((pkt[ihl].toInt() and 0xFF) shl 8) or (pkt[ihl + 1].toInt() and 0xFF)
        val dstPort = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        val seq = readInt(pkt, ihl + 4)
        val flags = pkt[ihl + 13].toInt() and 0xFF
        val tcpHdrLen = ((pkt[ihl + 12].toInt() shr 4) and 0x0F) * 4
        val key = "${InetAddress.getByAddress(dstIp).hostAddress}:$dstPort"

        if ((flags and 0x02) != 0) { // SYN
            if (streams.containsKey(key)) return
            val streamId = streamSeq.getAndIncrement()
            val st = TcpState(
                streamId = streamId,
                destIp = dstIp,
                destPort = dstPort,
                clientPort = srcPort,
                clientSeq = seq + 1,
                serverSeq = 1000,
                ackNum = seq + 1
            )
            streams[key] = st
            sendFrame(
                FrameCodec.encode(
                    Frame(FrameType.CONNECT, streamId, key.toByteArray())
                )
            )
            return
        }

        val st = streams[key] ?: return
        val payloadStart = ihl + tcpHdrLen
        if (payloadStart < end) {
            val data = pkt.copyOfRange(payloadStart, end)
            st.ackNum += data.size
            sendFrame(FrameCodec.encode(Frame(FrameType.DATA, st.streamId, data)))
        }
        if ((flags and 0x01) != 0 || (flags and 0x04) != 0) { // FIN o RST
            sendFrame(FrameCodec.encode(Frame(FrameType.CLOSE, st.streamId, ByteArray(0))))
            streams.remove(key)
        }
    }

    private fun handleUdp(pkt: ByteArray, ihl: Int, end: Int, dstIp: ByteArray) {
        if (end < ihl + 8) return
        val srcPort = ((pkt[ihl].toInt() and 0xFF) shl 8) or (pkt[ihl + 1].toInt() and 0xFF)
        val dstPort = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        val data = pkt.copyOfRange(ihl + 8, end)
        val host = InetAddress.getByAddress(dstIp).hostAddress ?: return
        val udpPayload = FrameCodec.encodeUdp(host, dstPort, data)
        sendFrame(FrameCodec.encode(Frame(FrameType.UDP, srcPort, udpPayload)))
    }

    private fun sendTcpControl(st: TcpState, flags: Int) {
        val tcp = ByteArray(20)
        // srcPort = puerto remoto (servidor), dstPort = puerto local del cliente
        tcp[0] = ((st.destPort shr 8) and 0xFF).toByte()
        tcp[1] = (st.destPort and 0xFF).toByte()
        tcp[2] = ((st.clientPort shr 8) and 0xFF).toByte()
        tcp[3] = (st.clientPort and 0xFF).toByte()
        writeInt(tcp, 4, st.serverSeq)
        writeInt(tcp, 8, st.ackNum)
        tcp[12] = 0x50
        tcp[13] = flags.toByte()
        tcp[14] = (-1).toByte(); tcp[15] = (-1).toByte() // ventana amplia
        val checksum = tcpChecksum(st.destIp, clientIp, tcp)
        tcp[16] = ((checksum shr 8) and 0xFF).toByte()
        tcp[17] = (checksum and 0xFF).toByte()
        writeIpPacket(st.destIp, clientIp, tcp, proto = 6)
    }

    private fun writeTcpDataToTun(st: TcpState, data: ByteArray) {
        var offset = 0
        val maxPayload = 1400
        while (offset < data.size) {
            val end = minOf(offset + maxPayload, data.size)
            val chunk = data.copyOfRange(offset, end)
            val tcp = ByteArray(20 + chunk.size)
            tcp[0] = ((st.destPort shr 8) and 0xFF).toByte()
            tcp[1] = (st.destPort and 0xFF).toByte()
            tcp[2] = ((st.clientPort shr 8) and 0xFF).toByte()
            tcp[3] = (st.clientPort and 0xFF).toByte()
            writeInt(tcp, 4, st.serverSeq)
            writeInt(tcp, 8, st.ackNum)
            tcp[12] = 0x50
            tcp[13] = 0x18 // PSH + ACK
            tcp[14] = (-1).toByte(); tcp[15] = (-1).toByte()
            System.arraycopy(chunk, 0, tcp, 20, chunk.size)
            val checksum = tcpChecksum(st.destIp, clientIp, tcp)
            tcp[16] = ((checksum shr 8) and 0xFF).toByte()
            tcp[17] = (checksum and 0xFF).toByte()
            st.serverSeq += chunk.size
            writeIpPacket(st.destIp, clientIp, tcp, proto = 6)
            offset = end
        }
    }

    private fun writeUdpToTun(host: String, port: Int, clientPort: Int, data: ByteArray) {
        val srcIp = InetAddress.getByName(host).address
        val udp = ByteArray(8 + data.size)
        udp[0] = ((port shr 8) and 0xFF).toByte()
        udp[1] = (port and 0xFF).toByte()
        udp[2] = ((clientPort shr 8) and 0xFF).toByte()
        udp[3] = (clientPort and 0xFF).toByte()
        val len = 8 + data.size
        udp[4] = ((len shr 8) and 0xFF).toByte()
        udp[5] = (len and 0xFF).toByte()
        System.arraycopy(data, 0, udp, 8, data.size)
        writeIpPacket(srcIp, clientIp, udp, proto = 17)
    }

    private fun writeIpPacket(srcIp: ByteArray, dstIp: ByteArray, transport: ByteArray, proto: Int) {
        val totalLen = 20 + transport.size
        val ip = ByteArray(totalLen)
        ip[0] = 0x45
        ip[2] = ((totalLen shr 8) and 0xFF).toByte()
        ip[3] = (totalLen and 0xFF).toByte()
        ip[8] = 64
        ip[9] = proto.toByte()
        System.arraycopy(srcIp, 0, ip, 12, 4)
        System.arraycopy(dstIp, 0, ip, 16, 4)
        val checksum = ipChecksum(ip)
        ip[10] = ((checksum shr 8) and 0xFF).toByte()
        ip[11] = (checksum and 0xFF).toByte()
        System.arraycopy(transport, 0, ip, 20, transport.size)
        try {
            output.write(ip)
            output.flush()
        } catch (e: Exception) {
            Log.e(tag, "writeIpPacket error: ${e.message}")
        }
    }

    private fun ipChecksum(header: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i < 20) {
            sum += ((header[i].toInt() and 0xFF) shl 8) or (header[i + 1].toInt() and 0xFF)
            i += 2
        }
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun tcpChecksum(srcIp: ByteArray, dstIp: ByteArray, tcp: ByteArray): Int {
        var sum = 0
        // Pseudo-header
        for (i in 0 until 4 step 2) {
            sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
            sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
        }
        sum += 6 // protocolo TCP
        sum += tcp.size
        // Cabecera + datos TCP (con checksum a 0 en bytes 16-17)
        var i = 0
        while (i < tcp.size - 1) {
            sum += ((tcp[i].toInt() and 0xFF) shl 8) or (tcp[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < tcp.size) sum += (tcp[i].toInt() and 0xFF) shl 8
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun readInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
        ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or
        (b[off + 3].toInt() and 0xFF)

    private fun writeInt(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 24) and 0xFF).toByte()
        b[off + 1] = ((v shr 16) and 0xFF).toByte()
        b[off + 2] = ((v shr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    fun stop() {
        running = false
        try { input.close() } catch (_: Exception) {}
        try { output.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }
}
