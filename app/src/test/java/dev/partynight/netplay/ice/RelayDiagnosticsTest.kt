package dev.partynight.netplay.ice

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayDiagnosticsTest {
    private val turn = "turn:global.relay.metered.ca:80"

    @Test
    fun relayAddressMeansNoRelayProblem() {
        assertNull(RelayDiagnostics.explain(true, relayAddressSeen = true, errors = listOf(IceServerError(turn, 401, ""))))
    }

    @Test
    fun rejectedLoginPointsAtGradleProperties() {
        val msg = RelayDiagnostics.explain(true, false, listOf(IceServerError(turn, 401, "Unauthorized")))!!
        assertTrue(msg, msg.contains("rejected the login"))
    }

    @Test
    fun loginErrorWinsOverUnreachableOnOtherTransports() {
        val errors = listOf(IceServerError("turns:global.relay.metered.ca:443?transport=tcp", 701, ""), IceServerError(turn, 401, ""))
        assertTrue(RelayDiagnostics.explain(true, false, errors)!!.contains("rejected the login"))
    }

    @Test
    fun unreachableRelay() {
        val msg = RelayDiagnostics.explain(true, false, listOf(IceServerError(turn, 701, "")))!!
        assertTrue(msg, msg.contains("Couldn't reach the relay"))
    }

    @Test
    fun stunErrorsAreIgnored() {
        val msg = RelayDiagnostics.explain(true, false, listOf(IceServerError("stun:stun.l.google.com:19302", 701, "")))!!
        assertTrue(msg, msg.contains("in time"))
    }

    @Test
    fun missingLogin() {
        assertTrue(RelayDiagnostics.explain(false, false, emptyList())!!.contains("No relay is set up"))
    }
}
