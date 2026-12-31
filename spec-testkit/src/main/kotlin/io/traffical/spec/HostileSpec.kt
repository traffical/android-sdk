package io.traffical.spec

import io.traffical.core.DecisionResult

/** `hostile_bundles.json`: malformed and extreme bundles that must never crash the host. */
object HostileSpec {
    private const val FILE = "hostile_bundles.json"

    private val fixture: JsonObject by lazy {
        SpecFixtures.json(FILE).also {
            it.requireKnownKeys(
                FILE,
                "description",
                "specSection",
                "context",
                "defaults",
                "bundleCases",
                "refreshHintCases",
                "dynamicCountCases",
            )
        }
    }

    val context: JsonObject get() = fixture["context"].asObject()
    val defaults: JsonObject get() = fixture["defaults"].asObject()

    /**
     * [decide] gets the raw bundle text. It returns `null` if the bundle was rejected, and a
     * decision for the fixture's context and defaults otherwise.
     */
    fun bundleCases(decide: (bundleJson: String) -> DecisionResult?): List<SpecCase> =
        cases("bundleCases") { case ->
            case.requireKnownKeys("bundle case", "name", "description", "expect", "bundleJson", "expectedAssignments")
            val decision = decide(case["bundleJson"].asString())
            when (case["expect"]) {
                "reject" -> assertSame("rejected", true, decision == null)
                "accept" -> {
                    if (decision == null) throw AssertionError("the bundle was rejected")
                    // The fixture lists only the parameters it makes a claim about.
                    case["expectedAssignments"]?.asObject()?.forEach { (key, value) ->
                        assertSame(key, value, decision.assignments[key])
                    }
                    assertSame("requested parameters", defaults.keys, decision.assignments.keys)
                }
                else -> throw AssertionError("unknown expectation ${case["expect"]}")
            }
        }

    fun refreshHintCases(clamp: (header: String) -> Long?): List<SpecCase> =
        cases("refreshHintCases") { case ->
            case.requireKnownKeys("refresh hint case", "name", "description", "input", "expectMs")
            assertSame("hint", (case["expectMs"] as Double?)?.toLong(), clamp(case["input"].asString()))
        }

    fun dynamicCountCases(count: (value: Any?) -> Int?): List<SpecCase> =
        cases("dynamicCountCases") { case ->
            case.requireKnownKeys("dynamic count case", "name", "description", "value", "expectCount")
            assertSame("count", (case["expectCount"] as Double?)?.toInt(), count(case["value"]))
        }

    private fun cases(
        section: String,
        run: (JsonObject) -> Unit,
    ): List<SpecCase> {
        val cases = fixture[section].asList().map { it.asObject() }
        if (cases.isEmpty()) throw AssertionError("$section is empty")
        return cases.map { SpecCase(FILE, "$section/${it["name"]}") { run(it) } }
    }
}
