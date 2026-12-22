package com.example.casavpn.bridge

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class WebRtcBridge(
    private val context: Context,
    private val roomId: String,
    private val isInitiator: Boolean, // true = Celular (ofrece), false = Tablet (espera)
    private val onChannelOpen: (DataChannel) -> Unit,
    private val onFrame: (ByteArray) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val tag = "WebRtcBridge"
    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var offerSent = false
    private val rxAccumulator = ByteArrayOutputStream()

    private val signal = SignalClient(
        roomId = roomId,
        role = if (isInitiator) "phone" else "tablet"
    ) { msg -> handleSignal(msg) }

    fun start() {
        initWebRtc()
        signal.connect(
            onReady = {
                onStatus("MQTT conectado. Buscando par...")
                signal.send(JSONObject().put("type", "ready"))
                if (isInitiator) {
                    Thread {
                        Thread.sleep(1500)
                        if (!offerSent) createOffer()
                    }.start()
                }
            },
            onError = { onStatus(it) }
        )
    }

    private fun initWebRtc() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(null, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(null))
            .createPeerConnectionFactory()

        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302")
                .createIceServer(),
            PeerConnection.IceServer.builder(
                listOf(
                    "turn:openrelay.metered.ca:80",
                    "turn:openrelay.metered.ca:443",
                    "turn:openrelay.metered.ca:443?transport=tcp"
                )
            ).setUsername("openrelayproject")
                .setPassword("openrelayproject")
                .createIceServer()
        )

        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        pc = factory?.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                onStatus("ICE: $state")
            }
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                val j = JSONObject().apply {
                    put("type", "candidate")
                    put("sdpMid", candidate.sdpMid)
                    put("sdpMLineIndex", candidate.sdpMLineIndex)
                    put("candidate", candidate.sdp)
                }
                signal.send(j)
            }
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: MediaStream?) {}
            override fun onRemoveStream(p0: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {
                dataChannel = channel
                attachChannel(channel)
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
                onStatus("WebRTC: $newState")
            }
            override fun onStandardizedIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
            override fun onSelectedCandidatePairChanged(event: org.webrtc.CandidatePairChangeEvent?) {}
            override fun onTrack(transceiver: RtpTransceiver?) {}
        })
    }

    private fun createOffer() {
        if (offerSent) return
        offerSent = true
        val init = DataChannel.Init().apply {
            ordered = true
            maxRetransmits = -1
            maxPacketLifeTime = -1
        }
        dataChannel = pc?.createDataChannel("tun", init)
        attachChannel(dataChannel)

        pc?.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                desc ?: return
                pc?.setLocalDescription(SdpObserverAdapter(), desc)
                val j = JSONObject().apply {
                    put("type", "offer")
                    put("sdp", desc.description)
                }
                signal.send(j)
                onStatus("Oferta enviada, esperando respuesta...")
            }
        }, MediaConstraints())
    }

    private fun attachChannel(channel: DataChannel?) {
        channel ?: return
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (channel.state() == DataChannel.State.OPEN) {
                    onStatus("Túnel de datos ABIERTO")
                    onChannelOpen(channel)
                } else {
                    onStatus("DataChannel: ${channel.state()}")
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer?) {
                buffer ?: return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                rxAccumulator.write(bytes)
                drainFrames()
            }
        })
    }

    private fun drainFrames() {
        val data = rxAccumulator.toByteArray()
        if (data.size < 7) return
        val buf = ByteBuffer.wrap(data)
        val type = buf.get().toInt()
        val streamId = buf.int
        val len = buf.short.toInt() and 0xFFFF
        val total = 7 + len
        if (data.size < total) return

        val frameBytes = data.copyOfRange(0, total)
        rxAccumulator.reset()
        if (data.size > total) {
            rxAccumulator.write(data, total, data.size - total)
        }
        onFrame(frameBytes)
        if (rxAccumulator.size() >= 7) drainFrames()
    }

    private fun handleSignal(msg: JSONObject) {
        when (msg.optString("type")) {
            "ready" -> {
                if (isInitiator && !offerSent) createOffer()
            }
            "offer" -> {
                val sdp = SessionDescription(SessionDescription.Type.OFFER, msg.getString("sdp"))
                pc?.setRemoteDescription(SdpObserverAdapter(), sdp)
                pc?.createAnswer(object : SdpObserverAdapter() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        desc ?: return
                        pc?.setLocalDescription(SdpObserverAdapter(), desc)
                        val j = JSONObject().apply {
                            put("type", "answer")
                            put("sdp", desc.description)
                        }
                        signal.send(j)
                        onStatus("Respuesta enviada")
                    }
                }, MediaConstraints())
            }
            "answer" -> {
                val sdp = SessionDescription(SessionDescription.Type.ANSWER, msg.getString("sdp"))
                pc?.setRemoteDescription(SdpObserverAdapter(), sdp)
                onStatus("Respuesta recibida")
            }
            "candidate" -> {
                val cand = IceCandidate(
                    msg.optString("sdpMid", "0"),
                    msg.optInt("sdpMLineIndex", 0),
                    msg.getString("candidate")
                )
                pc?.addIceCandidate(cand)
            }
        }
    }

    fun send(bytes: ByteArray) {
        val ch = dataChannel ?: return
        if (ch.state() != DataChannel.State.OPEN) return
        var offset = 0
        val maxChunk = 8000
        while (offset < bytes.size) {
            val end = minOf(offset + maxChunk, bytes.size)
            val chunk = bytes.copyOfRange(offset, end)
            ch.send(DataChannel.Buffer(ByteBuffer.wrap(chunk), true))
            offset = end
        }
    }

    fun stop() {
        try { dataChannel?.close() } catch (_: Exception) {}
        try { pc?.close() } catch (_: Exception) {}
        try { factory?.dispose() } catch (_: Exception) {}
        signal.close()
    }

    open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) { Log.e("Sdp", "create fail: $p0") }
        override fun onSetFailure(p0: String?) { Log.e("Sdp", "set fail: $p0") }
    }
}
