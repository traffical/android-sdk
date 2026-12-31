package io.traffical.core.internal

import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonSyntaxException
import io.traffical.core.internal.json.JsonValues
import io.traffical.core.internal.json.JsonWriter
import io.traffical.spec.SpecFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.Random
import java.util.UUID

class JsonTest {
    @Test
    fun `reads every kind of value`() {
        val text = """ {"a": [1, -2.5e3, true, false, null, "x\"\\\/\b\f\n\r\té😀"], "b": {}, "c": [], "a.b": 1E400} """
        val expected =
            mapOf(
                "a" to listOf(1.0, -2500.0, true, false, null, "x\"\\/\b\u000C\n\r\té😀"),
                "b" to emptyMap<String, Any?>(),
                "c" to emptyList<Any?>(),
                "a.b" to Double.POSITIVE_INFINITY,
            )
        assertEquals(expected, JsonReader.parse(text))
    }

    @Test
    fun `keeps the last of duplicate keys and accepts a byte order mark`() {
        assertEquals(mapOf("a" to 2.0), JsonReader.parse("\uFEFF{\"a\":1,\"a\":2}"))
    }

    @Test
    fun `rejects anything that is not strict JSON`() {
        val invalid =
            listOf(
                "", " ", "{", "}", "[", "[1,]", "[1 2]", "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{a:1}", "{'a':1}", "nul", "nulls",
                "True", "NaN", "Infinity", "-", "+1", "01", "-01", "1.", ".5", "1e", "1e+", "0x10", "1f", "1d", "\"", "\"\\\"", "\"\\x\"",
                "\"\\u12\"", "\"\\u12g4\"", "\"\u0001\"", "\"a\nb\"", "1 2", "{} x", "[1]]", "//c\n1", "\u0000", "1\u0000", "[\u0000]", "١",
            )
        for (text in invalid) assertThrows(JsonSyntaxException::class.java, { JsonReader.parse(text) }, text)
    }

    @Test
    fun `limits nesting instead of overflowing the stack`() {
        assertThrows(JsonSyntaxException::class.java) { JsonReader.parse("[".repeat(100_000)) }
        JsonReader.parse("[".repeat(200) + "]".repeat(200))
    }

    @Test
    fun `writes like JSON stringify`() {
        val value =
            linkedMapOf(
                "a" to listOf(1.0, 0.5, Double.NaN, Double.NEGATIVE_INFINITY, 1e21, null, true),
                "b\"\\\n\u0001" to "é😀\ud800x\udc00",
                "c" to 7L,
            )
        assertEquals(
            "{\"a\":[1,0.5,null,null,1e+21,null,true],\"b\\\"\\\\\\n\\u0001\":\"é😀\\ud800x\\udc00\",\"c\":7}",
            JsonWriter.write(value),
        )
    }

    @Test
    fun `reading and writing the fixtures loses nothing`() {
        for (name in SpecFixtures.names) {
            val value = JsonReader.parse(SpecFixtures.text(name))
            assertEquals(value, JsonReader.parse(JsonWriter.write(value)), name)
        }
    }

    @Test
    fun `random damage never causes anything but a syntax error`() {
        val random = Random(3)
        val source = SpecFixtures.text("hostile_bundles.json")
        repeat(3_000) {
            val text = StringBuilder(source)
            repeat(1 + random.nextInt(4)) {
                val at = random.nextInt(text.length)
                when (random.nextInt(3)) {
                    0 -> text.deleteCharAt(at)
                    1 -> text.insert(at, "{}[],:\"\\0-e.tu\u0000\ud800"[random.nextInt(16)])
                    else -> text.setLength(at + 1)
                }
            }
            try {
                JsonReader.parse(text.toString())
            } catch (_: JsonSyntaxException) {
                // Expected for most inputs.
            }
        }
    }

    @Test
    fun `normalizes host values to JSON values`() {
        val id = UUID.fromString("7d444840-9dc0-11d1-b245-5ffdce74fad2")
        val input =
            linkedMapOf<Any?, Any?>(
                "int" to 1,
                "long" to 5_000_000_000L,
                "float" to 0.1f,
                "big" to java.math.BigDecimal("2.5"),
                "unsigned" to 3u,
                "char" to 'c',
                "builder" to StringBuilder("text"),
                "uuid" to id,
                "enum" to Thread.State.NEW,
                "array" to intArrayOf(1, 2),
                "set" to linkedSetOf("a", Any()),
                "nested" to mapOf(1 to mapOf("x" to null), Any() to 1),
                "object" to Any(),
                null to "dropped",
                "null" to null,
            )
        val expected =
            mapOf(
                "int" to 1.0,
                "long" to 5e9,
                "float" to 0.1,
                "big" to 2.5,
                "unsigned" to 3.0,
                "char" to "c",
                "builder" to "text",
                "uuid" to id.toString(),
                "enum" to "NEW",
                "array" to listOf(1.0, 2.0),
                "set" to listOf("a", null),
                "nested" to mapOf("1" to mapOf("x" to null)),
                "null" to null,
            )
        @Suppress("UNCHECKED_CAST")
        assertEquals(expected, JsonValues.normalizeMap(input as Map<String, Any?>))
    }

    @Test
    fun `a value that is cyclic, endless or huge is left out, and the others stay`() {
        val cyclic = HashMap<String, Any?>()
        cyclic["a"] = cyclic
        cyclic["b"] = cyclic
        val unsupported =
            linkedMapOf<String, Any?>(
                "cyclic" to cyclic,
                "endless numbers" to generateSequence(0) { it + 1 }.asIterable(),
                "endless nulls" to generateSequence(0) { 0 }.map { null }.asIterable(),
                "endless keys" to EndlessMap(),
                "bytes" to ByteArray(60_000),
                "text" to "x".repeat(200_000),
                "object" to Any(),
                "exception" to broken { error("no") },
                "todo" to broken { TODO() },
                "assertion" to broken { throw AssertionError() },
                "recursion" to broken { it.toString() },
            )
        val reported = ArrayList<String>()
        val result =
            JsonValues.normalizeMap(unsupported + ("userId" to "u1")) { key, _ ->
                reported.add(key)
                JsonValues.UNSUPPORTED
            }
        assertEquals(mapOf("userId" to "u1"), result)
        assertEquals(unsupported.keys.toList(), reported)
        assertEquals(1, JsonValues.normalizeMap(mapOf("a" to Any())) { _, _ -> 1 }["a"])
    }

    private class EndlessMap : AbstractMap<Any, Any?>() {
        private class Entry(
            override val key: Any = Any(),
            override val value: Any? = 1,
        ) : Map.Entry<Any, Any?>

        override val entries =
            object : AbstractSet<Map.Entry<Any, Any?>>() {
                override val size get() = Int.MAX_VALUE

                override fun iterator(): Iterator<Map.Entry<Any, Any?>> = generateSequence { Entry() }.iterator()
            }
    }

    private fun broken(toString: (Any) -> String): CharSequence =
        object : CharSequence by "" {
            override fun toString(): String = toString(this)
        }

    @Test
    fun `limits the number of values it reads and the length it writes`() {
        assertEquals(listOf(1.0, 2.0), JsonReader.parse("[1,2]", maxValues = 3))
        assertThrows(JsonSyntaxException::class.java) { JsonReader.parse("[1,2]", maxValues = 2) }
        assertEquals("[1,2]", JsonWriter.writeOrNull(listOf(1.0, 2.0), 5))
        assertEquals(null, JsonWriter.writeOrNull(listOf(1.0, 2.0), 4))
        val text = "x".repeat(100_000)
        assertEquals(null, JsonWriter.writeOrNull(List(100_000) { text }, 1_000))
    }

    @Test
    fun `the copy is independent of the original and read-only`() {
        val list = arrayListOf<Any?>("a")
        val copy = JsonValues.normalizeMap(mapOf("list" to list))
        list.add("b")
        assertEquals(mapOf("list" to listOf("a")), copy)
        @Suppress("UNCHECKED_CAST")
        assertThrows(UnsupportedOperationException::class.java) { (copy as MutableMap<String, Any?>)["x"] = 1 }
    }
}
