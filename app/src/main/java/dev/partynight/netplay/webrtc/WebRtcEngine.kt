package dev.partynight.netplay.webrtc

import android.content.Context
import android.os.SystemClock
import dev.partynight.netplay.ice.IceServerError
import dev.partynight.netplay.ice.RelayDiagnostics
import dev.partynight.netplay.ice.RelayTestResult
import dev.partynight.protocol.IceServerConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.IceCandidateErrorEvent
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the process-wide WebRTC factory. We only use data channels (no audio/video tracks),
 * so no camera/microphone permissions are involved.
 */
class WebRtcEngine(context: Context) {
    private val appContext = context.applicationContext

    private val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions(),
        )
        PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .createPeerConnectionFactory()
    }

    fun createLink(
        remoteId: String,
        iceServers: List<IceServerConfig>,
        listener: PeerLink.Listener,
        relayOnly: Boolean = false,
    ): PeerLink = PeerLink(remoteId, factory, iceServers.map(::toIceServer), listener, relayOnly)

    /**
     * Asks the TURN relay for an address, without any other player involved. Success proves the
     * login is right and the relay is reachable from this network.
     */
    suspend fun testRelay(iceServers: List<IceServerConfig>, timeoutMs: Long = 10_000): RelayTestResult {
        val relays = iceServers.filter { cfg -> cfg.urls.any { it.startsWith("turn") } }
        if (relays.isEmpty()) return RelayTestResult(false, "Fill in the relay login first.")
        val gotRelay = CompletableDeferred<Unit>()
        val errors = ConcurrentHashMap<String, IceServerError>()
        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (candidate.sdp.contains(" typ relay")) gotRelay.complete(Unit)
            }
            override fun onIceCandidateError(event: IceCandidateErrorEvent) {
                val url = event.url ?: return
                errors[url] = IceServerError(url, event.errorCode, event.errorText.orEmpty())
            }
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
        }
        val config = PeerConnection.RTCConfiguration(relays.map(::toIceServer)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        val pc = factory.createPeerConnection(config, observer)
            ?: return RelayTestResult(false, "Couldn't start WebRTC on this device.")
        val channel = pc.createDataChannel("probe", DataChannel.Init())
        val started = SystemClock.elapsedRealtime()
        try {
            pc.createOffer(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) = pc.setLocalDescription(this, sdp)
                override fun onSetSuccess() = Unit
                override fun onCreateFailure(error: String?) = Unit
                override fun onSetFailure(error: String?) = Unit
            }, MediaConstraints())
            val ok = withTimeoutOrNull(timeoutMs) { gotRelay.await() } != null
            val elapsed = SystemClock.elapsedRealtime() - started
            return if (ok) {
                RelayTestResult(true, "Relay works: got a relay address in $elapsed ms.")
            } else {
                RelayTestResult(false, RelayDiagnostics.explain(true, false, errors.values)!!)
            }
        } finally {
            channel.dispose()
            pc.dispose()
        }
    }

    private fun toIceServer(config: IceServerConfig): PeerConnection.IceServer =
        PeerConnection.IceServer.builder(config.urls).apply {
            config.username?.let(::setUsername)
            config.credential?.let(::setPassword)
        }.createIceServer()
}
