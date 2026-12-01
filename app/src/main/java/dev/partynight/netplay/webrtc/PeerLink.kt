package dev.partynight.netplay.webrtc

import dev.partynight.netplay.ice.IceServerError
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.IceCandidateErrorEvent
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class PeerStatus { CONNECTING, CONNECTED, DISCONNECTED, FAILED }

/** How a live connection travels: straight between the phones, or through a TURN relay server. */
enum class ConnectionRoute { DIRECT, RELAYED }

/**
 * A WebRTC connection to one remote player with three data channels:
 *  - "control": reliable + ordered (lobby/session JSON messages)
 *  - "input":   unordered, zero retransmits — UDP semantics, so one lost packet never stalls
 *               newer ones (head-of-line blocking would be fatal at 60 inputs/second)
 *  - "bulk":    reliable + ordered binary for big transfers (save data, save states), kept apart
 *               so a multi-megabyte state never delays a control message
 *
 * Both channels are pre-negotiated with fixed IDs, so both peers create them up front and there is
 * no race waiting for onDataChannel.
 *
 * Listener callbacks arrive on WebRTC's internal threads; the caller must hop threads as needed.
 */
class PeerLink internal constructor(
    val remoteId: String,
    factory: PeerConnectionFactory,
    iceServers: List<PeerConnection.IceServer>,
    private val listener: Listener,
    relayOnly: Boolean = false,
) {
    interface Listener {
        fun onLocalIceCandidate(link: PeerLink, candidate: IceCandidate)
        fun onStatus(link: PeerLink, status: PeerStatus)
        fun onControlMessage(link: PeerLink, text: String)
        /** Hot path: called for every input/ping packet. Don't block. */
        fun onInputPacket(link: PeerLink, packet: ByteArray)
        fun onBulkMessage(link: PeerLink, message: ByteArray)
    }

    private val closed = AtomicBoolean(false)

    /** True once WebRTC got an address from the TURN relay (proves the relay login works). */
    @Volatile
    var relayAddressSeen = false
        private set
    private val iceErrors = java.util.concurrent.ConcurrentHashMap<String, IceServerError>()

    /** Latest error per ICE server URL, for diagnosing failed connections. */
    val iceServerErrors: Collection<IceServerError> get() = iceErrors.values
    private val pendingRemoteIce = ArrayList<IceCandidate>()
    private var remoteDescriptionSet = false

    @Volatile
    var status: PeerStatus = PeerStatus.CONNECTING
        private set

    private val pcObserver = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            if (candidate.sdp.contains(" typ relay")) relayAddressSeen = true
            if (!closed.get()) listener.onLocalIceCandidate(this@PeerLink, candidate)
        }

        override fun onIceCandidateError(event: IceCandidateErrorEvent) {
            val url = event.url ?: return
            iceErrors[url] = IceServerError(url, event.errorCode, event.errorText.orEmpty())
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            when (newState) {
                PeerConnection.PeerConnectionState.FAILED -> setStatus(PeerStatus.FAILED)
                PeerConnection.PeerConnectionState.DISCONNECTED,
                PeerConnection.PeerConnectionState.CLOSED -> setStatus(PeerStatus.DISCONNECTED)
                else -> Unit // CONNECTED is reported once the data channels are open
            }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit // channels are pre-negotiated
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
    }

    private val pc: PeerConnection
    private val control: DataChannel
    private val input: DataChannel
    private val bulk: DataChannel

    init {
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            // Test mode: offer only relay candidates, so the connection must go through TURN even
            // when the phones could reach each other directly.
            if (relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        pc = checkNotNull(factory.createPeerConnection(config, pcObserver)) { "Failed to create PeerConnection" }

        control = pc.createDataChannel("control", DataChannel.Init().apply {
            ordered = true
            negotiated = true
            id = CONTROL_CHANNEL_ID
        })
        input = pc.createDataChannel("input", DataChannel.Init().apply {
            ordered = false
            maxRetransmits = 0
            negotiated = true
            id = INPUT_CHANNEL_ID
        })
        bulk = pc.createDataChannel("bulk", DataChannel.Init().apply {
            ordered = true
            negotiated = true
            id = BULK_CHANNEL_ID
        })
        control.registerObserver(ChannelObserver(control, Kind.CONTROL))
        input.registerObserver(ChannelObserver(input, Kind.INPUT))
        bulk.registerObserver(ChannelObserver(bulk, Kind.BULK))
    }

    // ------------------------------------------------------------------ signaling (host offers)

    /** Host side: create and apply the offer, return its SDP to relay to the joiner. */
    suspend fun createOffer(): String {
        val offer = pc.awaitCreate(isOffer = true)
        pc.awaitSetLocal(offer)
        return offer.description
    }

    /** Joiner side: apply the host's offer, return our answer SDP. */
    suspend fun acceptOffer(sdp: String): String {
        pc.awaitSetRemote(SessionDescription(SessionDescription.Type.OFFER, sdp))
        onRemoteDescriptionSet()
        val answer = pc.awaitCreate(isOffer = false)
        pc.awaitSetLocal(answer)
        return answer.description
    }

    /** Host side: apply the joiner's answer. */
    suspend fun acceptAnswer(sdp: String) {
        pc.awaitSetRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
        onRemoteDescriptionSet()
    }

    /** Candidates can arrive before the remote description; buffer them until it's set. */
    fun addRemoteIceCandidate(candidate: IceCandidate) {
        if (closed.get()) return
        if (remoteDescriptionSet) pc.addIceCandidate(candidate) else pendingRemoteIce += candidate
    }

    private fun onRemoteDescriptionSet() {
        remoteDescriptionSet = true
        pendingRemoteIce.forEach { pc.addIceCandidate(it) }
        pendingRemoteIce.clear()
    }

    // ---------------------------------------------------------------------------------- sending

    fun sendControl(text: String): Boolean = send(control, text.toByteArray(Charsets.UTF_8), binary = false)

    fun sendInput(packet: ByteArray): Boolean = send(input, packet, binary = true)

    fun sendBulk(message: ByteArray): Boolean = send(bulk, message, binary = true)

    /** Bytes queued but not yet sent on the bulk channel (for flow control). */
    fun bulkBufferedAmount(): Long = if (closed.get()) 0 else bulk.bufferedAmount()

    private fun send(channel: DataChannel, bytes: ByteArray, binary: Boolean): Boolean {
        if (closed.get() || channel.state() != DataChannel.State.OPEN) return false
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), binary))
    }

    /**
     * Asks WebRTC which candidate pair it picked. If either end is a "relay" candidate, traffic goes
     * through the TURN server; otherwise the phones talk directly. Callback on a WebRTC thread;
     * null while the connection isn't established yet.
     */
    fun queryRoute(callback: (ConnectionRoute?) -> Unit) {
        if (closed.get()) return callback(null)
        pc.getStats { report ->
            val stats = report.statsMap
            val pairId = stats.values.firstOrNull { it.type == "transport" }?.members?.get("selectedCandidatePairId") as? String
            val pair = pairId?.let { stats[it] } ?: stats.values.firstOrNull {
                it.type == "candidate-pair" && it.members["state"] == "succeeded" && it.members["nominated"] == true
            }
            if (pair == null) return@getStats callback(null)
            val ends = listOf("localCandidateId", "remoteCandidateId").mapNotNull { stats[pair.members[it] as? String] }
            val relayed = ends.any { it.members["candidateType"] == "relay" }
            callback(if (relayed) ConnectionRoute.RELAYED else ConnectionRoute.DIRECT)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        control.unregisterObserver()
        input.unregisterObserver()
        bulk.unregisterObserver()
        pc.close()
        control.dispose()
        input.dispose()
        bulk.dispose()
        pc.dispose()
    }

    // --------------------------------------------------------------------------------- internals

    private fun setStatus(newStatus: PeerStatus) {
        if (closed.get() || status == newStatus) return
        status = newStatus
        listener.onStatus(this, newStatus)
    }

    private enum class Kind { CONTROL, INPUT, BULK }

    private inner class ChannelObserver(private val channel: DataChannel, private val kind: Kind) : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) = Unit

        override fun onStateChange() {
            val open = DataChannel.State.OPEN
            if (control.state() == open && input.state() == open && bulk.state() == open) {
                setStatus(PeerStatus.CONNECTED)
            } else if (channel.state() == DataChannel.State.CLOSED) {
                setStatus(PeerStatus.DISCONNECTED)
            }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (closed.get()) return
            val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
            when (kind) {
                Kind.CONTROL -> listener.onControlMessage(this@PeerLink, String(bytes, Charsets.UTF_8))
                Kind.INPUT -> listener.onInputPacket(this@PeerLink, bytes)
                Kind.BULK -> listener.onBulkMessage(this@PeerLink, bytes)
            }
        }
    }

    private companion object {
        const val CONTROL_CHANNEL_ID = 0
        const val INPUT_CHANNEL_ID = 1
        const val BULK_CHANNEL_ID = 2
    }
}

// ------------------------------------------------------------- callback -> coroutine adapters

private open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String?) = Unit
    override fun onSetFailure(error: String?) = Unit
}

private suspend fun PeerConnection.awaitCreate(isOffer: Boolean): SessionDescription =
    suspendCancellableCoroutine { cont ->
        val observer = object : SdpObserverAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) = cont.resume(sdp)
            override fun onCreateFailure(error: String?) =
                cont.resumeWithException(IllegalStateException("SDP create failed: $error"))
        }
        if (isOffer) createOffer(observer, MediaConstraints()) else createAnswer(observer, MediaConstraints())
    }

private suspend fun PeerConnection.awaitSetLocal(sdp: SessionDescription) = suspendCancellableCoroutine { cont ->
    setLocalDescription(object : SdpObserverAdapter() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(error: String?) =
            cont.resumeWithException(IllegalStateException("setLocalDescription failed: $error"))
    }, sdp)
}

private suspend fun PeerConnection.awaitSetRemote(sdp: SessionDescription) = suspendCancellableCoroutine { cont ->
    setRemoteDescription(object : SdpObserverAdapter() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(error: String?) =
            cont.resumeWithException(IllegalStateException("setRemoteDescription failed: $error"))
    }, sdp)
}
