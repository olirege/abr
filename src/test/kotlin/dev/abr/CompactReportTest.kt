package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompactReportTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun passingReportOmitsSuccessfulTasksAndStaysSmall() {
        val project = tempDir()
        val tasks = (1..80).map { index ->
            RawTaskTiming(":mod$index:compileDebugKotlin", "up-to-date", 4, 10)
        }
        val report = ReportBuilder.build(
            projectDir = project,
            log = "BUILD SUCCESSFUL in 1s\n",
            gradle = GradleRun(listOf("./gradlew", ":app:assembleDebug"), 0, listOf(":app:assembleDebug")),
            tasks = tasks,
            startedAt = java.time.Instant.parse("2026-12-23T00:00:00Z"),
            durationMs = 1200,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )
        val compact = ReportCompact.compact(report.copy(timingsFile = "build/abr/timings.json"), ReportLimits())
        assertTrue(compact.tasks.isEmpty())
        assertEquals(80, compact.taskCounts.total)
        assertEquals(80, compact.taskCounts.upToDate)
        val encoded = json.encodeToString(AgentReport.serializer(), compact)
        assertTrue(encoded.toByteArray().size < 700, "passing report was ${encoded.toByteArray().size} bytes")
        assertFalse(encoded.contains(":mod1:compileDebugKotlin"))
    }

    @Test
    fun repeatedLintFailuresCollapseAndHonorMaxFailures() {
        val failures = (1..25).map { index ->
            Failure(
                kind = "lint",
                file = "module$index/src/main/res/values/strings.xml",
                line = index,
                message = "Missing translation",
                hint = "Translate the string.",
                ruleId = "MissingTranslation",
                rawExcerpt = (1..20).joinToString("\n") { "excerpt line $it" },
            )
        } + Failure(kind = "compile", message = "type mismatch", file = "Broken.kt", line = 3)
        val report = AgentReport(
            status = "failure",
            projectDir = "/tmp/project",
            startedAt = "2026-12-23T00:00:00Z",
            durationMs = 10,
            gradle = GradleRun(listOf("/tmp/project/gradlew", ":app:lintDebug"), 1, listOf(":app:lintDebug")),
            summary = ReportSummary(failureCount = failures.size, kinds = mapOf("lint" to 25, "compile" to 1)),
            failures = failures,
        )
        val compact = ReportCompact.compact(report, ReportLimits(maxFailures = 1, excerptLines = 3, excerptBytes = 40))
        assertEquals(2, compact.summary.failureCount)
        assertEquals(1, compact.summary.truncated)
        assertEquals(1, compact.failures.size)
        val lint = compact.failures.single()
        assertEquals(25, lint.count)
        assertEquals(10, lint.locations!!.size)
        assertEquals(15, lint.locationsTruncated)
        assertTrue(lint.rawExcerpt!!.lines().size <= 3)
        assertTrue(lint.rawExcerpt!!.toByteArray().size <= 40)
        assertTrue(lint.rawExcerpt!!.length < failures.first().rawExcerpt!!.length)
        assertEquals(listOf("gradlew", ":app:lintDebug"), compact.gradle.command)
    }

    @Test
    fun timingsFlagKeepsFullTaskListInCliReport() {
        val project = tempDir()
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: ${project.absolutePath}/Broken.kt:4:1 Unresolved reference 'missing'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        File(project, "Broken.kt").writeText("fun broken() {}")
        val out = File(project, "report.json")
        val code = AbrCli.run(
            arrayOf(
                "parse", "--from-log", log.absolutePath,
                "--project-dir", project.absolutePath,
                "--out", out.absolutePath,
                "--timings",
            ),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
        )
        assertEquals(1, code)
        val report = json.parseToJsonElement(out.readText()).jsonObject
        assertEquals("1.2", report["schemaVersion"]!!.jsonPrimitive.content)
        assertTrue(report["tasks"]!!.jsonArray.isNotEmpty())
        assertTrue(File(project, "build/abr/timings.json").isFile)
        assertEquals("build/abr/timings.json", report["timingsFile"]!!.jsonPrimitive.content)
    }

    @Test
    fun maxFailuresTruncatesJsonAndLeavesSarifFull() {
        val project = tempDir()
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: ${project.absolutePath}/A.kt:1:1 Unresolved reference 'alpha'.
            e: ${project.absolutePath}/B.kt:2:1 Unresolved reference 'beta'.
            e: ${project.absolutePath}/C.kt:3:1 Unresolved reference 'gamma'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        File(project, "A.kt").writeText("fun a() {}")
        File(project, "B.kt").writeText("fun b() {}")
        File(project, "C.kt").writeText("fun c() {}")
        val jsonOut = File(project, "report.json")
        val code = AbrCli.run(
            arrayOf(
                "parse", "--from-log", log.absolutePath,
                "--project-dir", project.absolutePath,
                "--out", jsonOut.absolutePath,
                "--format", "both",
                "--max-failures", "1",
            ),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
        )
        assertEquals(1, code)
        val report = json.parseToJsonElement(jsonOut.readText()).jsonObject
        assertEquals(1, report["failures"]!!.jsonArray.size)
        assertEquals(3, report["summary"]!!.jsonObject["failureCount"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, report["summary"]!!.jsonObject["truncated"]!!.jsonPrimitive.content.toInt())
        val sarif = json.parseToJsonElement(File(project, "report.sarif").readText()).jsonObject
        assertEquals(3, sarif["runs"]!!.jsonArray.single().jsonObject["results"]!!.jsonArray.size)
    }

    @Test
    fun identicalCompileFailuresCollapseInJson() {
        val project = tempDir()
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: ${project.absolutePath}/A.kt:1:1 Unresolved reference 'missing'.
            e: ${project.absolutePath}/B.kt:2:1 Unresolved reference 'missing'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        File(project, "A.kt").writeText("fun a() {}")
        File(project, "B.kt").writeText("fun b() {}")
        val out = File(project, "report.json")
        val code = AbrCli.run(
            arrayOf(
                "parse", "--from-log", log.absolutePath,
                "--project-dir", project.absolutePath,
                "--out", out.absolutePath,
            ),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
        )
        assertEquals(1, code)
        val report = json.parseToJsonElement(out.readText()).jsonObject
        val failure = report["failures"]!!.jsonArray.single().jsonObject
        assertEquals(2, failure["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(2, failure["locations"]!!.jsonArray.size)
        assertTrue(failure["file"]!!.jsonPrimitive.content.endsWith("A.kt"))
    }

    private fun tempDir(): File {
        val dir = File.createTempFile("abr-compact", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
