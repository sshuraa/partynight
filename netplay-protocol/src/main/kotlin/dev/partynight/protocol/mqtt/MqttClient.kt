package dev.partynight.protocol.mqtt

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A byte pipe to one broker (a WebSocket in the app, in-memory in tests). */
interface MqttWire {
    suspend fun send(bytes: ByteArray)
    /** Next chunk of bytes from the broker, or null once the connection is closed. */
    suspend fun receive(): ByteArray?
    suspend fun close()
}

/** Opens a wire to one broker. [name] is for logs and error messages. */
interface MqttWireFactory {
    val name: String
    suspend fun open(): MqttWire
}

/** MQTT over WebSocket with Ktor (brokers expect the "mqtt" WebSocket subprotocol). */
class KtorMqttWireFactory(private val http: HttpClient, private val url: String) : MqttWireFactory {
    override val name: String get() = url

    override suspend fun open(): MqttWire {
        val session = http.webSocketSession(url) { header("Sec-WebSocket-Protocol", "mqtt") }
        return KtorMqttWire(session)
    }

    private class KtorMqttWire(private val session: DefaultClientWebSocketSession) : MqttWire {
        override suspend fun send(bytes: ByteArray) = session.send(Frame.Binary(true, bytes))
        override suspend fun receive(): ByteArray? {
            for (frame in session.incoming) if (frame is Frame.Binary) return frame.readBytes()
            return null
        }
        override suspend fun close() = runCatching { session.close() }.let { }
    }
}

class MqttMessage(val topic: String, val payload: ByteArray)

/** Minimal MQTT 3.1.1 client: QoS 0, one connection, keep-alive pings, last will. */
class MqttClient(private val wire: MqttWire, private val scope: CoroutineScope, val brokerName: String) {
    private val _messages = MutableSharedFlow<MqttMessage>(extraBufferCapacity = 512)
    val messages: SharedFlow<MqttMessage> = _messages.asSharedFlow()

    /** Completes when the connection to the broker is gone. */
    val closed = CompletableDeferred<Unit>()

    private val sendLock = Mutex()
    private val connAck = CompletableDeferred<Int>()
    private val pendingSubAcks = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private val nextPacketId = AtomicInteger(1)
    private var readerJob: Job? = null
    private var pingJob: Job? = null

    suspend fun connect(clientId: String, will: MqttCodec.Will?, keepAliveSec: Int = 30, timeoutMs: Long = 6_000) {
        readerJob = scope.launch { readLoop() }
        send(MqttCodec.connect(clientId, keepAliveSec, will))
        val code = withTimeout(timeoutMs) { connAck.await() }
        if (code != 0) throw IOException("$brokerName refused the connection (code $code)")
        pingJob = scope.launch {
            while (isActive) {
                delay(keepAliveSec * 1000L / 2)
                runCatching { send(MqttCodec.pingReq()) }
            }
        }
    }

    suspend fun subscribe(topic: String, timeoutMs: Long = 6_000) {
        val id = nextPacketId.getAndIncrement() and 0xFFFF
        val ack = CompletableDeferred<Unit>()
        pendingSubAcks[id] = ack
        send(MqttCodec.subscribe(id, topic))
        withTimeout(timeoutMs) { ack.await() }
    }

    suspend fun publish(topic: String, payload: ByteArray) = send(MqttCodec.publish(topic, payload))

    suspend fun disconnect() {
        runCatching { send(MqttCodec.disconnect()) }
        shutdown()
    }

    private suspend fun send(bytes: ByteArray) = sendLock.withLock { wire.send(bytes) }

    private suspend fun readLoop() {
        val parser = MqttCodec.Parser()
        try {
            while (true) {
                val chunk = wire.receive() ?: break
                for (packet in parser.feed(chunk)) handle(packet)
            }
        } catch (_: Exception) {
            // connection dropped or garbage from the broker: treat as closed
        } finally {
            connAck.completeExceptionally(IOException("$brokerName closed the connection"))
            pendingSubAcks.values.forEach { it.completeExceptionally(IOException("$brokerName closed the connection")) }
            pingJob?.cancel()
            closed.complete(Unit)
        }
    }

    private suspend fun handle(packet: MqttCodec.Packet) {
        when (packet) {
            is MqttCodec.Packet.ConnAck -> connAck.complete(packet.returnCode)
            is MqttCodec.Packet.SubAck -> pendingSubAcks.remove(packet.packetId)?.complete(Unit)
            is MqttCodec.Packet.Publish -> {
                if (packet.qos == 1) runCatching { send(MqttCodec.pubAck(packet.packetId)) }
                _messages.emit(MqttMessage(packet.topic, packet.payload))
            }
            else -> Unit
        }
    }

    private suspend fun shutdown() {
        pingJob?.cancel()
        wire.close()
        readerJob?.cancel()
        closed.complete(Unit)
    }
}
