package io.traffical.spec

import io.traffical.core.internal.json.JsonReader

typealias JsonObject = Map<String, Any?>

/** The sdk-spec fixtures, read with the SDK's own parser so that every number is a double. */
object SpecFixtures {
    val names: List<String> by lazy { text("index.txt").lines().filter { it.isNotBlank() } }

    fun text(name: String): String {
        val stream =
            requireNotNull(SpecFixtures::class.java.getResourceAsStream("/traffical-spec/$name")) {
                "fixture $name is not on the classpath"
            }
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    fun json(name: String): JsonObject = JsonReader.parse(text(name)).asObject()
}

@Suppress("UNCHECKED_CAST")
fun Any?.asObject(): JsonObject = this as? Map<String, Any?> ?: throw AssertionError("expected a JSON object, got $this")

fun Any?.asList(): List<Any?> = this as? List<Any?> ?: throw AssertionError("expected a JSON array, got $this")

fun Any?.asString(): String = this as? String ?: throw AssertionError("expected a string, got $this")

fun Any?.asInt(): Int = (this as? Double)?.toInt() ?: throw AssertionError("expected a number, got $this")

/** Fails on a key the harness does not know, so that a new kind of assertion cannot be skipped. */
fun JsonObject.requireKnownKeys(
    what: String,
    vararg known: String,
) {
    val unknown = keys - known.toSet()
    if (unknown.isNotEmpty()) throw AssertionError("$what has keys this harness does not check: $unknown")
}

fun assertSame(
    what: String,
    expected: Any?,
    actual: Any?,
) {
    if (expected != actual) throw AssertionError("$what: expected <$expected> but was <$actual>")
}

fun assertClose(
    what: String,
    expected: Double,
    actual: Double?,
) {
    if (actual == null || Math.abs(expected - actual) > TOLERANCE) {
        throw AssertionError("$what: expected <$expected> but was <$actual>")
    }
}

private const val TOLERANCE = 1e-6
