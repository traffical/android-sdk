package io.traffical.core.internal.event

import io.traffical.core.InternalTrafficalApi
import java.security.SecureRandom

/** Event IDs: a prefix for the kind of event, and a ULID, which sorts by creation time. */
@InternalTrafficalApi
public class EventIds(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()

    public fun decision(): String = "dec_" + ulid()

    public fun exposure(): String = "exp_" + ulid()

    public fun track(): String = "trk_" + ulid()

    public fun assignment(): String = "asn_" + ulid()

    private fun ulid(): String {
        val out = CharArray(TIME_LENGTH + RANDOM_LENGTH)
        var time = clock().coerceIn(0, MAX_TIME)
        for (index in TIME_LENGTH - 1 downTo 0) {
            out[index] = ALPHABET[(time and 0x1F).toInt()]
            time = time shr BITS_PER_CHARACTER
        }
        // One byte per character. 256 is a multiple of 32, so masking keeps the draw uniform.
        val bytes = ByteArray(RANDOM_LENGTH).also(random::nextBytes)
        for (index in bytes.indices) out[TIME_LENGTH + index] = ALPHABET[bytes[index].toInt() and 0x1F]
        return String(out)
    }

    private companion object {
        /** Crockford's Base32. */
        const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        const val TIME_LENGTH = 10
        const val RANDOM_LENGTH = 16
        const val BITS_PER_CHARACTER = 5
        const val MAX_TIME = (1L shl 48) - 1
    }
}
