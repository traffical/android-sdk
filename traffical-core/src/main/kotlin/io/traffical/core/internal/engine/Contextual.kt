package io.traffical.core.internal.engine

import io.traffical.core.internal.bundle.Coefficients
import io.traffical.core.internal.bundle.Policy
import io.traffical.core.internal.hash.AssignmentHash
import io.traffical.core.internal.number.Numbers

/** An allocation picked by weight, and the probability it had. */
internal class WeightedChoice(
    val index: Int,
    val probability: Double,
)

/**
 * Contextual bandit scoring: a linear score per allocation, softmax, a probability floor, and a
 * deterministic draw. The order of the floating-point operations is part of the contract.
 */
internal object Contextual {
    private const val MIN_GAMMA = 1e-10

    /** `null` if the policy has no trained model or no allocations. */
    fun choose(
        policy: Policy,
        context: Map<String, Any?>,
        unitKeyValue: String,
    ): WeightedChoice? {
        val model = policy.contextualModel ?: return null
        if (policy.allocations.isEmpty()) return null
        val features = Features(context)
        val scoreByKey = HashMap<String, Double>()
        val scores =
            DoubleArray(policy.allocations.size) { index ->
                val allocation = policy.allocations[index]
                // By key: a display name that differs from the key would silently miss.
                val key = allocation.key ?: allocation.name
                // Keys can repeat, and nothing keeps a bundle from repeating one very often.
                scoreByKey.getOrPut(key) { model.coefficients[key]?.let { score(it, features) } ?: model.defaultScore }
            }
        val probabilities = applyFloor(softmax(scores, model.gamma), model.probabilityFloor)
        val index = AssignmentHash.weightedSelection(probabilities, "ctx:$unitKeyValue:${policy.id}")
        return WeightedChoice(index, probabilities[index])
    }

    private fun score(
        coefficients: Coefficients,
        features: Features,
    ): Double {
        var score = coefficients.intercept
        for (feature in coefficients.numeric) {
            val value = features.number(feature.key)
            score += if (value == null) feature.missing else feature.coefficient * value
        }
        for (feature in coefficients.categorical) {
            score += features.string(feature.key)?.let { feature.values[it] } ?: feature.missing
        }
        return score
    }

    fun softmax(
        scores: DoubleArray,
        gamma: Double,
    ): DoubleArray {
        if (scores.size == 1) return doubleArrayOf(1.0)
        val temperature = Math.max(gamma, MIN_GAMMA)
        val scaled = DoubleArray(scores.size) { scores[it] / temperature }
        var max = Double.NEGATIVE_INFINITY
        for (value in scaled) max = Math.max(max, value)
        // Math.exp may differ in the last bit between devices. StrictMath may not.
        val exponentials = DoubleArray(scaled.size) { StrictMath.exp(scaled[it] - max) }
        var sum = 0.0
        for (value in exponentials) sum += value
        // Scores that overflowed. No allocation can be preferred, so all of them are equal.
        if (!(sum > 0.0) || sum.isInfinite()) return uniform(scores.size)
        return DoubleArray(exponentials.size) { exponentials[it] / sum }
    }

    fun applyFloor(
        probabilities: DoubleArray,
        floor: Double,
    ): DoubleArray {
        if (floor <= 0.0) return probabilities
        val effectiveFloor = Math.min(floor, 1.0 / probabilities.size)
        val raised = DoubleArray(probabilities.size) { Math.max(probabilities[it], effectiveFloor) }
        var sum = 0.0
        for (value in raised) sum += value
        return DoubleArray(raised.size) { raised[it] / sum }
    }
}

/** The context as model input. Remembers string forms, as every allocation asks for the same ones. */
private class Features(
    private val context: Map<String, Any?>,
) {
    private val strings = HashMap<String, String?>()

    fun number(key: String): Double? = Numbers.finiteOrNull(context[key])

    fun string(key: String): String? = strings.getOrPut(key) { scalarString(context[key]) }
}

internal fun uniform(count: Int): DoubleArray = DoubleArray(count) { 1.0 / count }
