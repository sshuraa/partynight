package dev.partynight.signaling

import dev.partynight.protocol.IceServerConfig
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Hands each client its STUN/TURN list.
 *
 * STUN alone is enough for most home Wi-Fi. Mobile carriers often use symmetric NAT/CGNAT, where
 * direct peer-to-peer fails; then traffic must go through a TURN relay (e.g. coturn on a small VPS).
 * Credentials follow coturn's REST scheme (use-auth-secret): username = "<expiry>:<id>",
 * password = base64(HMAC-SHA1(secret, username)). They expire, so the secret never leaves the server.
 */
class IceServerProvider(
    private val stunUrls: List<String>,
    private val turnUrls: List<String>,
    private val turnSecret: String?,
    private val credentialTtlSeconds: Long = 6 * 60 * 60,
) {
    fun iceServersFor(playerId: String): List<IceServerConfig> = buildList {
        if (stunUrls.isNotEmpty()) add(IceServerConfig(stunUrls))
        if (turnUrls.isNotEmpty() && turnSecret != null) {
            val username = "${System.currentTimeMillis() / 1000 + credentialTtlSeconds}:$playerId"
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(turnSecret.toByteArray(), "HmacSHA1")) }
            val password = Base64.getEncoder().encodeToString(mac.doFinal(username.toByteArray()))
            add(IceServerConfig(turnUrls, username, password))
        }
    }

    companion object {
        fun fromEnvironment(): IceServerProvider {
            fun list(name: String) = System.getenv(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            return IceServerProvider(
                stunUrls = list("STUN_URLS") ?: listOf("stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"),
                turnUrls = list("TURN_URLS").orEmpty(),
                turnSecret = System.getenv("TURN_SECRET"),
            )
        }
    }
}
