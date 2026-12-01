package dev.partynight.netplay.ice

/** One failed attempt to use an ICE server, as WebRTC reports it (onIceCandidateError). */
data class IceServerError(val url: String, val code: Int, val text: String)

/** Outcome of the "Test relay" button. */
data class RelayTestResult(val ok: Boolean, val message: String)

/**
 * Turns WebRTC's raw ICE errors into a sentence a player can act on. Only TURN errors matter here:
 * STUN errors are common and harmless (e.g. no IPv6), so they're ignored.
 *
 * TURN error codes seen in practice: 401 = login rejected, 701 = server unreachable (blocked or no
 * network), 300-699 = other server-side refusals.
 */
object RelayDiagnostics {
    const val LOGIN_REJECTED = 401
    const val UNREACHABLE = 701

    fun turnErrors(errors: Collection<IceServerError>): List<IceServerError> =
        errors.filter { it.url.startsWith("turn") }

    /**
     * Why this device has no relay path, or null when the relay worked on this side.
     * [relayAddressSeen]: WebRTC produced a "typ relay" candidate, i.e. the relay login succeeded.
     */
    fun explain(relayConfigured: Boolean, relayAddressSeen: Boolean, errors: Collection<IceServerError>): String? {
        if (relayAddressSeen) return null
        if (!relayConfigured) return "No relay is set up (Library ⋮ → Lobby server → Relay)."
        val turn = turnErrors(errors)
        return when {
            turn.any { it.code == LOGIN_REJECTED } ->
                "The relay rejected the login. Check the relay username and credential in " +
                    "Library ⋮ → Lobby server."
            turn.isNotEmpty() && turn.all { it.code == UNREACHABLE } ->
                "Couldn't reach the relay server. This network may block it, or there's no internet."
            turn.isNotEmpty() ->
                "The relay refused the connection (error ${turn.first().code}: ${turn.first().text.ifBlank { "no details" }})."
            else -> "Didn't get a relay address in time."
        }
    }
}
