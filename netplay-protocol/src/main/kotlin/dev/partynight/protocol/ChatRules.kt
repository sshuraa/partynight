package dev.partynight.protocol

/**
 * Rules for chat messages, applied by the sender (for instant feedback) and again by the host
 * (the authority: it relays messages, so a modified app can't bypass them).
 */
object ChatRules {
    const val MAX_LENGTH = 200

    /** Messages allowed per player within [RATE_WINDOW_MS], before the host starts dropping them. */
    const val RATE_LIMIT = 5
    const val RATE_WINDOW_MS = 4_000L

    /**
     * Cleans a message: drops control characters (no fake line breaks or terminal tricks),
     * collapses runs of whitespace, trims, and cuts to [MAX_LENGTH]. Null if nothing is left.
     */
    fun sanitize(raw: String): String? {
        val cleaned = buildString(minOf(raw.length, MAX_LENGTH * 2)) {
            var lastWasSpace = false
            for (ch in raw) {
                val c = if (ch.isWhitespace()) ' ' else ch
                if (c == ' ') {
                    if (!lastWasSpace) append(' ')
                    lastWasSpace = true
                } else if (!c.isISOControl() && Character.getType(c) != Character.FORMAT.toInt()) {
                    append(c)
                    lastWasSpace = false
                }
            }
        }.trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.length <= MAX_LENGTH) return cleaned
        // Don't cut a surrogate pair (emoji) in half.
        val end = if (Character.isHighSurrogate(cleaned[MAX_LENGTH - 1])) MAX_LENGTH - 1 else MAX_LENGTH
        return cleaned.substring(0, end).trimEnd()
    }

    /** Host-side flood protection: at most [RATE_LIMIT] messages per player per [RATE_WINDOW_MS]. */
    class RateLimiter(private val limit: Int = RATE_LIMIT, private val windowMs: Long = RATE_WINDOW_MS) {
        private val recent = HashMap<Int, ArrayDeque<Long>>()

        fun allow(slot: Int, nowMs: Long): Boolean {
            val times = recent.getOrPut(slot) { ArrayDeque() }
            while (times.isNotEmpty() && nowMs - times.first() >= windowMs) times.removeFirst()
            if (times.size >= limit) return false
            times.addLast(nowMs)
            return true
        }

        fun forget(slot: Int) {
            recent.remove(slot)
        }

        fun forgetAll() = recent.clear()
    }
}
