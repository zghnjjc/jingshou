package com.jingshu.adguard.data

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reason codes must reach [DiagnosticReasons] by constant, never by literal.
 *
 * The contract object describes itself as the compile-time guard for this vocabulary, but a
 * literal compiles just as happily, and [DiagnosticStore.format] then rewrites the unknown value
 * to `other` — the code disappears from the record with no failure anywhere. This test is what
 * makes the claim true: it scans the production sources for quoted strings that equal a code.
 *
 * The scan runs over `app/src/main/java` only. Test sources may name codes as fixtures.
 */
class ReasonCodeLiteralUsageTest {

    private val moduleDir: File = File(System.getProperty("user.dir").orEmpty()).absoluteFile
    private val root: File = generateSequence(moduleDir) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile }
        ?: moduleDir.parentFile
        ?: moduleDir

    @Test fun `reason codes are referenced by constant, not by literal`() {
        val contract = File(root, "app/src/main/java/com/jingshu/adguard/data/DiagnosticReasons.kt")
        assertTrue("contract object missing at " + contract.absolutePath, contract.isFile)
        val sourceRoot = File(root, "app/src/main/java")
        val sources = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.canonicalFile != contract.canonicalFile }
            .toList()
        assertTrue("no Kotlin sources found under " + sourceRoot, sources.isNotEmpty())

        val offenses = sources.flatMap { file ->
            Regex("\"([a-z][a-z0-9_]*)\"").findAll(file.readText()).mapNotNull { match ->
                val code = match.groupValues[1]
                if (code in DiagnosticReasons.ALL) file.name + ": " + code else null
            }
        }
        assertTrue(
            "reference reason codes through DiagnosticReasons instead of literals: " +
                offenses.distinct().joinToString(),
            offenses.isEmpty()
        )
    }
}
