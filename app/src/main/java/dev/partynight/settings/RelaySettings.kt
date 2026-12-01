package dev.partynight.settings

/** How this device logs in to the Metered TURN relay, set in Library ⋮ → Lobby server. */
enum class RelayMode {
    /** No relay of our own (a host may still share theirs when we join). */
    OFF,

    /** Static username + credential from the Metered dashboard. */
    LOGIN,

    /** Metered app name + API key; fresh credentials are fetched for each session. */
    API_KEY,
}

data class RelaySettings(
    val mode: RelayMode = RelayMode.OFF,
    val username: String = "",
    val credential: String = "",
    val meteredApp: String = "",
    val meteredApiKey: String = "",
    /** TURN host for [RelayMode.LOGIN], as shown in the Metered dashboard snippet. */
    val server: String = DEFAULT_SERVER,
) {
    /** True when the chosen mode has everything it needs. */
    val isComplete: Boolean
        get() = when (mode) {
            RelayMode.OFF -> false
            RelayMode.LOGIN -> username.isNotEmpty() && credential.isNotEmpty()
            RelayMode.API_KEY -> meteredApp.isNotEmpty() && meteredApiKey.isNotEmpty()
        }

    /** Strips paste debris from every field (see [cleanSecret]). */
    fun cleaned(): RelaySettings = copy(
        username = cleanSecret(username),
        credential = cleanSecret(credential),
        meteredApp = cleanAppName(meteredApp),
        meteredApiKey = cleanSecret(meteredApiKey),
        server = cleanHost(server).ifEmpty { DEFAULT_SERVER },
    )

    companion object {
        /** Paid plans and the free trial. The free 20 GB plan uses [FREE_PLAN_SERVER] instead. */
        const val DEFAULT_SERVER = "global.relay.metered.ca"
        const val FREE_PLAN_SERVER = "standard.relay.metered.ca"

        /** Accepts "standard.relay.metered.ca" or a whole URL like "turn:standard.relay.metered.ca:80?transport=tcp". */
        fun cleanHost(value: String): String {
            var v = value.trim().trim('"', '\'', ',', ' ', '<', '>')
            v = v.substringAfter("://").removePrefix("turns:").removePrefix("turn:").removePrefix("stun:")
            v = v.substringBefore('/').substringBefore('?').substringBefore(':')
            return v.lowercase().filter { it.isLetterOrDigit() || it == '.' || it == '-' }
        }

        /**
         * Metered logins and keys are letters and digits only, so anything else at either end is
         * paste debris: quotes, brackets, commas, spaces (copied from their JavaScript snippet).
         */
        fun cleanSecret(value: String): String = value.trim { !it.isLetterOrDigit() || it.code > 127 }

        /** Accepts "myapp", "myapp.metered.live" or "https://myapp.metered.live/…". */
        fun cleanAppName(value: String): String =
            cleanSecret(value.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(".metered.live"))
    }
}
