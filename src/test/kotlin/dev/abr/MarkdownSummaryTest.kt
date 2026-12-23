package dev.abr

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownSummaryTest {
    @Test
    fun successSummaryHasStatusAndNoFailures() {
        val markdown = MarkdownSummary.render(report(status = "success", failures = emptyList()))
        assertContains(markdown, "## abr")
        assertContains(markdown, "**Status:** `success`")
        assertContains(markdown, "**Failures:** 0")
        assertContains(markdown, "No failures.")
        assertFalse(markdown.contains("### Failures"))
    }

    @Test
    fun failureSummaryLinksFileAndLineAndPrintsHint() {
        val markdown = MarkdownSummary.render(
            report(
                status = "failure",
                failures = listOf(
                    Failure(
                        kind = "compile",
                        task = ":app:compileDebugKotlin",
                        file = "app/src/main/java/com/example/abr/MainActivity.kt",
                        line = 11,
                        message = "Return type mismatch: expected 'kotlin.Int', actual 'kotlin.String'.",
                        hint = "The value's type does not match the type required at this location.",
                    ),
                ),
            ),
            pathPrefix = "fixtures/kotlin-error",
        )
        assertContains(markdown, "**Status:** `failure`")
        assertContains(
            markdown,
            "[`fixtures/kotlin-error/app/src/main/java/com/example/abr/MainActivity.kt:11`](fixtures/kotlin-error/app/src/main/java/com/example/abr/MainActivity.kt#L11)",
        )
        assertContains(markdown, "Hint: The value's type does not match the type required at this location.")
        assertContains(markdown, "`:app:compileDebugKotlin`")
    }

    @Test
    fun collapsedFailureListsExtraLocationsAndEscapesMarkdown() {
        val markdown = MarkdownSummary.render(
            report(
                status = "failure",
                failures = listOf(
                    Failure(
                        kind = "lint",
                        file = "values/strings.xml",
                        line = 4,
                        message = "Use *bold* and [links]",
                        hint = "Fix the <issue>",
                        count = 2,
                        locations = listOf(
                            FailureLocation("values/strings.xml", 4),
                            FailureLocation("values-bn/strings.xml", 8),
                        ),
                        locationsTruncated = 1,
                    ),
                ),
            ),
        )
        assertContains(markdown, "×2")
        assertContains(markdown, "Use \\*bold\\* and \\[links\\]")
        assertContains(markdown, "Fix the &lt;issue&gt;")
        assertContains(markdown, "[`values-bn/strings.xml:8`](values-bn/strings.xml#L8)")
        assertContains(markdown, "(1 more omitted)")
        assertTrue(markdown.contains("### Failures"))
    }

    private fun report(status: String, failures: List<Failure>): AgentReport =
        AgentReport(
            status = status,
            projectDir = "/tmp/project",
            startedAt = "2026-12-23T00:00:00Z",
            durationMs = 1200,
            gradle = GradleRun(listOf("gradlew", ":app:assembleDebug"), if (status == "success") 0 else 1, listOf(":app:assembleDebug")),
            taskCounts = TaskCounts(total = 4, failed = if (failures.isEmpty()) 0 else 1, executed = 3, upToDate = 1, skipped = 0),
            summary = ReportSummary(failureCount = failures.size, kinds = failures.groupingBy { it.kind }.eachCount()),
            failures = failures,
            logFile = "build/abr/gradle.log",
        )
}
