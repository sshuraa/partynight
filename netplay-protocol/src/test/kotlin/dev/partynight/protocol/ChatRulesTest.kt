package dev.partynight.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatRulesTest {
    @Test
    fun sanitizeTrimsCollapsesAndDropsControlCharacters() {
        assertEquals("gg wp", ChatRules.sanitize("  gg \n\t  wp  "))
        assertEquals("hi there", ChatRules.sanitize("hi\u0000 \u001Bthere"))
        assertEquals("ab", ChatRules.sanitize("a‎b")) // invisible direction mark
        assertNull(ChatRules.sanitize("   \n "))
        assertEquals("Mario 🎲 time", ChatRules.sanitize("Mario 🎲 time"))
    }

    @Test
    fun longMessagesAreCutWithoutBreakingEmoji() {
        assertEquals(ChatRules.MAX_LENGTH, ChatRules.sanitize("x".repeat(500))!!.length)
        val nearLimit = "x".repeat(ChatRules.MAX_LENGTH - 1) + "🎲" // emoji straddles the limit
        val cut = ChatRules.sanitize(nearLimit)!!
        assertFalse(Character.isHighSurrogate(cut.last()), "must not end in half an emoji")
    }

    @Test
    fun rateLimiterAllowsBurstsThenRecovers() {
        val limiter = ChatRules.RateLimiter(limit = 3, windowMs = 1_000)
        assertTrue(limiter.allow(2, 0))
        assertTrue(limiter.allow(2, 100))
        assertTrue(limiter.allow(2, 200))
        assertFalse(limiter.allow(2, 300), "4th message inside the window is dropped")
        assertTrue(limiter.allow(3, 300), "other players are unaffected")
        assertTrue(limiter.allow(2, 1_001), "the oldest message has aged out")
    }

    @Test
    fun chatMessageRoundTrips() {
        val msg: ControlMessage = ControlMessage.Chat("hello", fromSlot = 2, name = "Sam")
        val json = SignalJson.encodeToString(ControlMessage.serializer(), msg)
        assertTrue(json.contains("\"type\":\"chat\""), json)
        assertEquals(msg, SignalJson.decodeFromString(ControlMessage.serializer(), json))
        // A joiner's message carries only the text.
        assertEquals(
            ControlMessage.Chat("hi"),
            SignalJson.decodeFromString(ControlMessage.serializer(), """{"type":"chat","text":"hi"}"""),
        )
    }
}
