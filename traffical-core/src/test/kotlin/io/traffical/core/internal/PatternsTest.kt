package io.traffical.core.internal

import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.pattern.LinearPattern
import io.traffical.core.internal.pattern.PlatformPattern
import io.traffical.core.internal.pattern.TextPattern
import io.traffical.spec.ParitySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Duration

class PatternsTest {
    /** The cases come from `parity/patterns.mjs`. More of them: `-Ptraffical.patternCases=<file>`. */
    @Test
    fun `matches like JavaScript`() {
        val file = System.getProperty("traffical.patternCases")
        val source = if (file.isNullOrEmpty()) ParitySpec.patterns() else File(file).inputStream()
        var count = 0
        for (line in source.bufferedReader().lineSequence()) {
            val (pattern, text, expected) = JsonReader.parse(line) as List<*>
            val compiled = LinearPattern.compile(pattern as String)
            assertNotNull(compiled, "not covered: $line")
            assertEquals(expected, compiled!!.isFoundIn(text as String), line)
            count++
        }
        println("$count patterns match like JavaScript")
    }

    @Test
    fun `patterns that would take forever do not`() {
        val email = "^([a-zA-Z0-9])(([\\-.]|[_]+)?([a-zA-Z0-9]+))*(@){1}[a-z0-9]+[.]{1}(([a-z]{2,3})|([a-z]{2,3}[.]{1}[a-z]{2,3}))$"
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals(false, isFound(email, "a".repeat(5_000)))
            assertEquals(true, isFound(email, "some.one@example.com"))
            assertEquals(false, isFound("^(a+)+$", "a".repeat(10_000) + "b"))
            assertEquals(false, isFound("(.*)(.*)(.*)x", "a".repeat(10_000)))
            assertEquals(true, isFound("(a?){40}a{40}", "a".repeat(40)))
            assertEquals(false, isFound("((a{50}){50}){50}", "a".repeat(1_000)))
            // More work than any text that makes sense.
            assertEquals(false, isFound("a", "b".repeat(100_000_000)))
        }
    }

    @Test
    fun `the platform matches what is left, if it is harmless`() {
        assertEquals(true, isFound("^(?=.*\\d)(?!.*x).{3,}$", "ab1"))
        assertEquals(false, isFound("^(?=.*\\d)(?!.*x).{3,}$", "xb1"))
        assertEquals(true, isFound("(?i)^PRO$", "pro"))
        assertEquals(true, isFound("(a|b)\\1", "bb"))
        assertEquals(true, isFound("(?!a[)]+)\\)(x|y)", ")x"))
        // Limits on the length of the text.
        assertEquals(false, isFound("(?=.*1)(?=.*2).*", "12".repeat(300)))
        for (harmful in listOf(
            "(?=x)(a+)+",
            "(?=x)(a|a)*b",
            "(?=x)((a*)b)*",
            "(?=x)(?:a+b?){2,}",
            "(?=x)" + "a?".repeat(30),
            "(?=.*1)(?=.*2)(?=.*3).*",
            "\\Q[\\E(?=x)(a+)+",
            "(?x)#[\n(a+)+",
            "(?=x))",
            "(?=x",
        )) {
            assertNull(PlatformPattern.compile(harmful), harmful)
        }
    }

    @Test
    fun `a pattern that is not valid matches nothing`() {
        for (pattern in listOf("(", ")", "[", "a{2,1}", "*", "a**", "\\", "\\u12", "(?<1>a)", "[b-a]", "(".repeat(5_000))) {
            assertNull(TextPattern.compile(pattern), pattern)
        }
    }

    private fun isFound(
        pattern: String,
        text: String,
    ): Boolean = TextPattern.compile(pattern)?.isFoundIn(text) ?: false
}
