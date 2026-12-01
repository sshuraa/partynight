package dev.partynight.protocol

import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Six-character room codes that are easy to read aloud and type on a phone.
 *
 * The alphabet drops look-alikes (0/O, 1/I/L), leaving 31 symbols:
 * 31^6 ≈ 887 million codes, so random collisions are negligible and guessing is impractical
 * (the server also rate-limits join attempts).
 */
object RoomCode {
    const val LENGTH = 6
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    private val secureRandom: Random = SecureRandom().asKotlinRandom()

    fun generate(random: Random = secureRandom): String =
        buildString(LENGTH) { repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** Uppercases and strips spaces/dashes. Returns null if the result isn't a valid code. */
    fun normalize(input: String): String? {
        val cleaned = input.uppercase().filter { it.isLetterOrDigit() }
        return cleaned.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** Keeps only characters that can appear in a code, for live filtering of a text field. */
    fun sanitizePartial(input: String): String =
        input.uppercase().filter { it in ALPHABET }.take(LENGTH)

    /** "ABCDEF" -> "ABC-DEF" for display. */
    fun format(code: String): String =
        if (code.length == LENGTH) "${code.take(3)}-${code.drop(3)}" else code
}
