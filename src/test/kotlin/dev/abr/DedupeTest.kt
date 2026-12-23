package dev.abr

import kotlin.test.Test
import kotlin.test.assertEquals

class DedupeTest {
    @Test
    fun removesDuplicateFailures() {
        val failure = Failure(
            kind = "compile",
            file = "Foo.kt",
            line = 1,
            column = 2,
            message = "Unresolved reference: x",
        )
        val deduped = ReportBuilder.dedupe(listOf(failure, failure.copy(task = ":app:compileDebugKotlin")))
        assertEquals(1, deduped.size)
    }

    @Test
    fun collapsesRepeatedJavacErrorWithDifferentCaretColumns() {
        val log = """
            > Task :compileJava
            /tmp/abr-project/src/main/java/demo/Broken.java:4: error: incompatible types: String cannot be converted to int
                int n = "no";
                        ^
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':compileJava'.
            > Compilation failed; see the compiler output below.
              /tmp/abr-project/src/main/java/demo/Broken.java:4: error: incompatible types: String cannot be converted to int
                  int n = "no";
                          ^
              1 error
            BUILD FAILED
        """.trimIndent()
        val report = ReportBuilder.build(
            projectDir = java.io.File("/tmp/abr-project"),
            log = log,
            gradle = GradleRun(listOf("./gradlew"), 1, listOf("compileJava")),
            tasks = emptyList(),
            startedAt = java.time.Instant.parse("2026-12-23T00:00:00Z"),
            durationMs = 12,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )
        val compile = report.failures.filter { it.kind == "compile" }
        assertEquals(1, compile.size, report.failures.toString())
        assertEquals(4, compile.single().line)
        assertEquals("incompatible types: String cannot be converted to int", compile.single().message)
    }
}
