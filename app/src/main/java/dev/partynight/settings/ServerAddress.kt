package dev.partynight.settings

/**
 * Turns whatever the user typed into a full signaling WebSocket URL, so "192.168.0.10" just works:
 *   "192.168.0.10"            -> ws://192.168.0.10:8080/ws
 *   "lobby.example.com"       -> wss://lobby.example.com/ws   (a domain is assumed to have TLS)
 *   "ws://10.0.0.5:9000"      -> ws://10.0.0.5:9000/ws
 *   "https://lobby.example.com/ws" -> wss://lobby.example.com/ws
 */
object ServerAddress {
    const val DEFAULT_PORT = 8080

    fun normalize(input: String): String? {
        var s = input.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null

        val scheme = when {
            s.startsWith("ws://", true) || s.startsWith("http://", true) -> "ws"
            s.startsWith("wss://", true) || s.startsWith("https://", true) -> "wss"
            else -> null
        }
        s = s.substringAfter("://").trimEnd('/')
        val host = s.substringBefore('/').substringBefore(':')
        if (host.isEmpty()) return null
        val port = s.substringBefore('/').substringAfter(':', "").takeIf { it.isNotEmpty() }
        if (port != null && port.toIntOrNull()?.let { it in 1..65535 } != true) return null
        val path = s.substringAfter('/', "").let { if (it.isEmpty()) "/ws" else "/$it" }

        val isLocal = isLocalHost(host)
        val finalScheme = scheme ?: if (isLocal) "ws" else "wss"
        val finalPort = port ?: if (finalScheme == "ws" && isLocal) DEFAULT_PORT.toString() else null
        return buildString {
            append(finalScheme).append("://").append(host)
            if (finalPort != null) append(':').append(finalPort)
            append(path)
        }
    }

    /** IP literals, localhost and *.local names are treated as "a PC on my network". */
    private fun isLocalHost(host: String): Boolean =
        host.all { it.isDigit() || it == '.' } || host == "localhost" || host.endsWith(".local")
}
