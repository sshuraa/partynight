package dev.partynight.protocol.lobby

import dev.partynight.protocol.ErrorCode
import dev.partynight.protocol.GameFingerprint
import dev.partynight.protocol.Platform
import dev.partynight.protocol.ServerMessage
import dev.partynight.protocol.SignalPayload
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RoomRegistryTest {
    private val game = GameFingerprint(Platform.GAMECUBE, "GP5E01", 0, "disc0", "Mario Party 5")
    private val registry = RoomRegistry({ listOf(dev.partynight.protocol.IceServerConfig(listOf("stun:example"))) })

    private class Inbox : MessageSink {
        val messages = mutableListOf<ServerMessage>()
        override suspend fun send(message: ServerMessage) { messages += message }
    }

    @Test
    fun joinersFillSlots2To4ThenRoomIsFull() = runBlocking {
        val host = Inbox()
        val created = registry.create("Host", game, host) as JoinResult.Ok
        val code = created.room.code

        val joiners = List(3) { Inbox() }
        val slots = joiners.mapIndexed { i, inbox ->
            (registry.join(code.lowercase(), "P$i", inbox) as JoinResult.Ok).member.info.slot
        }
        assertEquals(listOf(2, 3, 4), slots)
        assertEquals(3, host.messages.count { it is ServerMessage.PlayerJoined })

        val rejected = registry.join(code, "Late", Inbox())
        assertIs<JoinResult.Rejected>(rejected)
        assertEquals(ErrorCode.ROOM_FULL, rejected.code)
    }

    @Test
    fun freedSlotIsReused() = runBlocking {
        val created = registry.create("Host", game, Inbox()) as JoinResult.Ok
        val p2 = registry.join(created.room.code, "A", Inbox()) as JoinResult.Ok
        registry.join(created.room.code, "B", Inbox())
        registry.leave(p2.room, p2.member)
        val again = registry.join(created.room.code, "C", Inbox()) as JoinResult.Ok
        assertEquals(2, again.member.info.slot)
    }

    @Test
    fun hostLeavingClosesRoomAndRelayIsStarOnly() = runBlocking {
        val hostInbox = Inbox()
        val created = registry.create("Host", game, hostInbox) as JoinResult.Ok
        val aInbox = Inbox()
        val bInbox = Inbox()
        val a = registry.join(created.room.code, "A", aInbox) as JoinResult.Ok
        val b = registry.join(created.room.code, "B", bInbox) as JoinResult.Ok

        registry.relay(created.room, a.member, b.member.info.id, SignalPayload.Offer("x"))
        assertTrue(bInbox.messages.none { it is ServerMessage.Relayed }, "joiner->joiner must be refused")

        registry.relay(created.room, created.member, a.member.info.id, SignalPayload.Offer("sdp"))
        assertTrue(aInbox.messages.any { it is ServerMessage.Relayed })

        registry.leave(created.room, created.member)
        assertTrue(aInbox.messages.last() is ServerMessage.RoomClosed)
        assertEquals(0, registry.roomCount())
    }

    @Test
    fun lockedRoomRejectsJoins() = runBlocking {
        val created = registry.create("Host", game, Inbox()) as JoinResult.Ok
        registry.setLocked(created.room, created.member, true)
        val result = registry.join(created.room.code, "Late", Inbox())
        assertEquals(ErrorCode.ROOM_LOCKED, (result as JoinResult.Rejected).code)
    }
}
