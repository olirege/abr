package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FromLogTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesPlainCompileLogWithoutRebuild() {
        val project = tempDir()
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: file://${project.absolutePath}/app/src/main/java/com/example/Broken.kt:5:27 Initializer type mismatch: expected 'Int', actual 'String'.
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:compileDebugKotlin'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        val out = File(project, "build/agent-report.json")
        val stdout = StringBuilder()
        val code = AbrCli.run(
            arrayOf("parse", "--from-log", log.absolutePath, "--project-dir", project.absolutePath, "--out", out.absolutePath),
            stdout = stdout,
            stderr = StringBuilder(),
        )
        assertEquals(1, code, stdout.toString())
        val report = json.parseToJsonElement(out.readText()).jsonObject
        assertEquals("1.2", report["schemaVersion"]!!.jsonPrimitive.content)
        assertEquals("log", report["source"]!!.jsonPrimitive.content)
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val failure = report["failures"]!!.jsonArray.single().jsonObject
        assertEquals("compile", failure["kind"]!!.jsonPrimitive.content)
        assertEquals("app/src/main/java/com/example/Broken.kt", failure["file"]!!.jsonPrimitive.content)
        assertEquals(5, failure["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(failure["message"]!!.jsonPrimitive.content.contains("type mismatch", ignoreCase = true))
        val task = report["tasks"]!!.jsonArray.first { it.jsonObject["path"]!!.jsonPrimitive.content == ":app:compileDebugKotlin" }.jsonObject
        assertEquals("failed", task["status"]!!.jsonPrimitive.content)
        assertTrue(task["durationMs"] is JsonNull, task.toString())
        assertTrue(stdout.toString().contains("duration unknown") || stdout.toString().contains("durations unavailable"))
    }

    @Test
    fun parsesStdinAndAnsiColoredLog() {
        val project = tempDir()
        val colored = buildString {
            appendLine("> Task :app:compileDebugKotlin FAILED")
            append("\u001B[31me: ${project.absolutePath}/app/src/main/java/Broken.kt:4:10 Unresolved reference 'missing'.\u001B[0m")
            appendLine()
            appendLine("\u001B[31;1mBUILD FAILED\u001B[0;39m in 1s")
        }
        val out = File(project, "from-stdin.json")
        val code = AbrCli.run(
            arrayOf("parse", "--from-log", "-", "--project-dir", project.absolutePath, "--out", out.absolutePath),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
            stdin = ByteArrayInputStream(colored.toByteArray()),
        )
        assertEquals(1, code)
        val failure = json.parseToJsonElement(out.readText()).jsonObject["failures"]!!.jsonArray.single().jsonObject
        assertEquals("compile", failure["kind"]!!.jsonPrimitive.content)
        assertEquals(4, failure["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(failure["message"]!!.jsonPrimitive.content.contains("Unresolved reference"))
    }

    @Test
    fun parsesJunitFailureFromLogWhenXmlMissing() {
        val project = tempDir()
        val testSrc = File(project, "app/src/test/java/com/example/abr/MathTest.kt")
        testSrc.parentFile.mkdirs()
        testSrc.writeText("class MathTest")
        val log = """
            > Task :app:testDebugUnitTest FAILED
            MathTest > addsWrong FAILED
                java.lang.AssertionError at MathTest.kt:9
            FAILURE: Build failed with an exception.
            Execution failed for task ':app:testDebugUnitTest'.
            BUILD FAILED in 1s
        """.trimIndent()
        val report = ReportBuilder.build(
            projectDir = project,
            log = log,
            gradle = GradleRun(command = listOf("abr", "parse"), exitCode = 1, requestedTasks = listOf(":app:testDebugUnitTest")),
            tasks = emptyList(),
            startedAt = java.time.Instant.now(),
            durationMs = 1,
            logFile = null,
            includeWarnings = false,
            source = "log",
            logTasks = LogTasks.parse(log),
        )
        val failure = report.failures.single { it.kind == "test" }
        assertEquals("addsWrong", failure.method)
        assertEquals("MathTest", failure.className)
        assertEquals("app/src/test/java/com/example/abr/MathTest.kt", failure.file)
        assertEquals(9, failure.line)
        assertTrue(failure.hint!!.contains("JUnit XML was not available"))
    }

    @Test
    fun parsesLintConsoleAndSummaryWhenReportsMissing() {
        val project = tempDir()
        val detailed = """
            > Task :app:lintDebug FAILED
            /tmp/app/src/main/java/com/example/abr/MainActivity.kt:11: Error: Call requires API level 26 (current min is 21): android.app.NotificationChannel() [NewApi]
            BUILD FAILED in 1s
        """.trimIndent()
        val lint = LintParserHelper.console(project, detailed)
        assertEquals("NewApi", lint.single().ruleId)
        assertEquals(11, lint.single().line)

        val summaryOnly = """
            > Task :app:lintDebug FAILED
            Lint found 3 errors, 5 warnings. First failure:
            > Lint found errors in the project; aborting build.
            BUILD FAILED in 1s
        """.trimIndent()
        val summary = LintParserHelper.console(project, summaryOnly).single()
        assertEquals("lint", summary.kind)
        assertTrue(summary.message.contains("3"))
        assertTrue(summary.file == null)
    }

    @Test
    fun reconstructsRichConsoleFailureLines() {
        val rich = File("/tmp/abr-r2-failing-test-rich.log")
        val raw = if (rich.isFile) {
            rich.readText()
        } else {
            "\u001B[31mMathTest > addsWrong \u001B[31mFAILED\u001B[39m\n    java.lang.AssertionError at MathTest.kt:9\n\u001B[31;1mBUILD FAILED\u001B[0;39m in 1s\n"
        }
        val normalized = AnsiNormalizer.normalize(raw)
        assertTrue(normalized.contains("MathTest > addsWrong FAILED"), normalized)
        assertTrue(normalized.contains("BUILD FAILED"), normalized)
        assertTrue(!normalized.contains('\u001B'))
    }

    private fun tempDir(): File {
        val dir = File.createTempFile("abr-from-log", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}

private object LintParserHelper {
    fun console(project: File, log: String) =
        dev.abr.parsers.LintParser.parseProject(ParseOptions(project), log)
}
