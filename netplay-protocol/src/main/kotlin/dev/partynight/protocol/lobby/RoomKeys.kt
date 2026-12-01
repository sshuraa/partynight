package dev.partynight.protocol.lobby

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Turns a room code into (a) private MQTT topic names and (b) an AES-256-GCM key.
 *
 * Public brokers let anyone read any topic, so everything is encrypted and authenticated with a
 * key only people who know the room code have. The topic id is derived separately (different salt),
 * and both derivations use PBKDF2 so the topic doesn't cheaply reveal the code. It's light
 * protection sized for a game lobby: the code is short and meant to be shared with friends.
 */
class RoomKeys private constructor(private val key: ByteArray, val topicId: String) {

    val hostTopic: String get() = "$TOPIC_ROOT/$topicId/h"   // joiners -> host
    val roomTopic: String get() = "$TOPIC_ROOT/$topicId/r"   // host -> everyone (room closed)
    fun clientTopic(clientId: String): String = "$TOPIC_ROOT/$topicId/c/$clientId" // host -> one joiner

    /** nonce(12) | ciphertext+tag. The topic is authenticated too, so messages can't be moved between topics. */
    fun seal(topic: String, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(topic.toByteArray(Charsets.UTF_8))
        return nonce + cipher.doFinal(plaintext)
    }

    /** Null if the message wasn't sealed with this room's key (another app's traffic, tampering). */
    fun open(topic: String, sealed: ByteArray): ByteArray? {
        if (sealed.size <= NONCE_BYTES + 16) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, NONCE_BYTES))
            cipher.updateAAD(topic.toByteArray(Charsets.UTF_8))
            cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val TOPIC_ROOT = "partynight/v1"
        private const val NONCE_BYTES = 12
        private const val ITERATIONS = 20_000
        private val random = SecureRandom()

        /** ~20-60 ms on a phone; call off the main thread. [code] must already be normalized. */
        fun derive(code: String): RoomKeys {
            val key = pbkdf2(code, "partynight/v1/key", 256)
            val topic = pbkdf2(code, "partynight/v1/topic", 128).joinToString("") { "%02x".format(it) }
            return RoomKeys(key, topic)
        }

        private fun pbkdf2(code: String, salt: String, bits: Int): ByteArray =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(code.toCharArray(), salt.toByteArray(), ITERATIONS, bits))
                .encoded
    }
}
