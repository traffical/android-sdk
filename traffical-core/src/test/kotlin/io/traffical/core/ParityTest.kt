package io.traffical.core

import io.traffical.spec.ParitySpec
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Compares the engine with the one of the JavaScript SDK. The repository has some hundred cases.
 * To run more of them:
 *
 *     ./gradlew :traffical-core:test -Ptraffical.parityCases=<file>
 */
class ParityTest {
    @Test
    fun `resolves like the JavaScript engine`() {
        val file = System.getProperty("traffical.parityCases")
        val source = if (file.isNullOrEmpty()) ParitySpec.decisions() else File(file).inputStream()
        println("${ParitySpec.checkDecisions(source)} decisions are identical")
    }
}
