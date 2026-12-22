package com.example.casavpn.bridge

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.webrtc.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class WebRtcBridge(
    private val context: Context,
    private val roomId: String,
    private val isInitiator: Boolean,
    private val onChannelOpen: (DataChannel) -> Unit,
    private val onFrame: (ByteArray) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val tag = "WebRtcBridge"
    private val executor = Executors.newSingleThreadExecutor()
    private val initialized = AtomicBoolean(false)
    private val offerSent = AtomicBoolean(false)

    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private val rxAccumulator = ByteArrayOutputStream()

    private val signal = SignalClient(
        roomId = roomId,
        role = if (isInitiator) "phone" else "tablet"
    ) { msg -> handleSignal(msg) }

    fun start() {
        executor.execute {
            try {
                initWebRtc()
                onStatus("Conectando señalización MQTT...")
                signal.connect(
                    onReady = {
                        try {
                            onStatus("MQTT conectado y suscrito. Buscando par...")
                            signal.send(JSONObject().put("type", "ready"))
                            if (isInitiator) {
                                executor.execute {
                                    try {
                                        Thread.sleep(2000)
                                        if (!offerSent.get()) createOffer()
                                    } catch (_: Throwable) {}
                                }
                            }
                        } catch (t: Throwable) {
                            onStatus("Error ready: ${t.message ?: t.javaClass.simpleName}")
                        }
                    },
                    onError = { err -> onStatus(err) }
                )
            } catch (t: Throwable) {
                Log.e(tag, "start error", t)
                onStatus("Error WebRTC: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    private fun initWebRtc() {
        if (initialized.compareAndSet(false, true)) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .createInitializationOptions()
            )
        }
        if (factory == null) {
            factory = PeerConnectionFactory.builder()
                .createPeerConnectionFactory()
        }
        if (pc != null) return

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
                try {
                    val j = JSONObject().apply {
                        put("type", "candidate")
                        put("sdpMid", candidate.sdpMid)
                        put("sdpMLineIndex", candidate.sdpMLineIndex)
                        put("candidate", candidate.sdp)
                    }
                    signal.send(j)
                } catch (_: Throwable) {}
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
        if (offerSent.get()) return
        offerSent.set(true)
        executor.execute {
            try {
                val init = DataChannel.Init().apply {
                    ordered = true
                    maxRetransmits = -1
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
            } catch (t: Throwable) {
                onStatus("Error oferta: ${t.message ?: t.javaClass.simpleName}")
            }
        }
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
                try {
                    val bytes = ByteArray(buffer.data.remaining())
                    buffer.data.get(bytes)
                    rxAccumulator.write(bytes)
                    drainFrames()
                } catch (_: Throwable) {}
            }
        })
    }

    private fun drainFrames() {
        try {
            val data = rxAccumulator.toByteArray()
            if (data.size < 7) return
            val buf = ByteBuffer.wrap(data)
            buf.get()
            buf.int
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
        } catch (_: Throwable) {}
    }

    private fun handleSignal(msg: JSONObject) {
        executor.execute {
            try {
                when (msg.optString("type")) {
                    "ready" -> {
                        if (isInitiator && !offerSent.get()) {
                            createOffer()
                        } else if (!isInitiator) {
                            onStatus("Celular listo. Esperando oferta...")
                        }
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
            } catch (t: Throwable) {
                onStatus("Error señal: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun send(bytes: ByteArray) {
        try {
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
        } catch (_: Throwable) {}
    }

    fun stop() {
        try { dataChannel?.close() } catch (_: Throwable) {}
        try { pc?.close() } catch (_: Throwable) {}
        try { factory?.dispose() } catch (_: Throwable) {}
        try { signal.close() } catch (_: Throwable) {}
        try { rxAccumulator.reset() } catch (_: Throwable) {}
        offerSent.set(false)
        try { executor.shutdownNow() } catch (_: Throwable) {}
    }

    open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) { Log.e("Sdp", "create fail: $p0") }
        override fun onSetFailure(p0: String?) { Log.e("Sdp", "set fail: $p0") }
    }
}
