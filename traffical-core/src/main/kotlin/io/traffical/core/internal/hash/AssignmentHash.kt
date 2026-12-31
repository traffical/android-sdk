package io.traffical.core.internal.hash

import io.traffical.core.InternalTrafficalApi
import java.security.MessageDigest

/**
 * The assignment hash, contract v2. Bucketing and weighted selection both use it, and every
 * Traffical SDK must produce the same bits for the same input.
 */
@InternalTrafficalApi
public object AssignmentHash {
    private const val HASH_BYTES = 8
    private const val UNIFORM_MODULUS = 1L shl 53
    private const val REPLACEMENT_CHARACTER = '\uFFFD'

    /** The bucket of a unit in a layer: SHA-256 of a length-framed input, modulo [bucketCount]. */
    public fun bucket(
        unitKeyValue: String,
        layerId: String,
        bucketCount: Int,
    ): Int {
        if (bucketCount <= 0) return 0
        return unsignedRemainder(hash64(input(unitKeyValue, layerId)), bucketCount.toLong()).toInt()
    }

    /** The framed hash input. Lengths are in UTF-8 bytes, so separators inside values are harmless. */
    public fun input(
        unitKeyValue: String,
        layerId: String,
    ): String {
        val unitLength = utf8(unitKeyValue).size
        val layerLength = utf8(layerId).size
        return "traffical:assignment:v2|u:$unitLength:$unitKeyValue|l:$layerLength:$layerId"
    }

    /** The first 8 bytes of the SHA-256 digest of [input], big-endian. Treat it as unsigned. */
    public fun hash64(input: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(utf8(input))
        var hash = 0L
        for (index in 0 until HASH_BYTES) hash = (hash shl 8) or (digest[index].toLong() and 0xFF)
        return hash
    }

    /** A uniform value in [0, 1) derived from [seed]. */
    public fun uniform(seed: String): Double = (hash64(seed) and (UNIFORM_MODULUS - 1)).toDouble() / UNIFORM_MODULUS.toDouble()

    /**
     * Picks an index with probability proportional to [weights], deterministically for a [seed].
     * If the weights do not add up to more than the drawn value, the last index wins.
     */
    public fun weightedSelection(
        weights: DoubleArray,
        seed: String,
    ): Int {
        if (weights.size <= 1) return 0
        val random = uniform(seed)
        var cumulative = 0.0
        for (index in weights.indices) {
            cumulative += weights[index]
            if (random < cumulative) return index
        }
        return weights.size - 1
    }

    /**
     * `value % modulus` for an unsigned [value]. Written out because `Long.remainderUnsigned` is
     * missing before API 26. [modulus] is at most 2^53, so doubling a remainder cannot overflow.
     */
    private fun unsignedRemainder(
        value: Long,
        modulus: Long,
    ): Long {
        val halfRemainder = (value ushr 1) % modulus
        return (halfRemainder * 2 + (value and 1)) % modulus
    }

    /**
     * UTF-8 with lone surrogates written as U+FFFD, as JavaScript's `TextEncoder` does. The JVM
     * encoder writes `?` for them, which would put the unit into another bucket.
     */
    private fun utf8(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (value.none { it.isSurrogate() }) return bytes
        val sanitized = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            val paired = char.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()
            if (paired) {
                sanitized.append(char).append(value[index + 1])
                index++
            } else {
                sanitized.append(if (char.isSurrogate()) REPLACEMENT_CHARACTER else char)
            }
            index++
        }
        return sanitized.toString().toByteArray(Charsets.UTF_8)
    }
}
