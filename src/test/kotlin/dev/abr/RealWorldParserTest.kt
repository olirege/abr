package dev.abr

import dev.abr.parsers.JunitXmlParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RealWorldParserTest {
    private val repoRoot = File(System.getProperty("abr.repoRoot") ?: ".")

    @Test
    fun nestedModuleUnitTestKeepsFullGradlePath() {
        val project = tempDir()
        val source = File(
            project,
            "feature/bookmarks/impl/src/test/kotlin/com/example/BookmarksViewModelTest.kt",
        )
        source.parentFile.mkdirs()
        source.writeText("class BookmarksViewModelTest")
        val xml = File(
            project,
            "feature/bookmarks/impl/build/test-results/testDemoDebugUnitTest/TEST-com.example.BookmarksViewModelTest.xml",
        )
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.example.BookmarksViewModelTest" tests="1" failures="1">
              <testcase name="stateIsInitiallyLoading" classname="com.example.BookmarksViewModelTest" time="0.01">
                <failure message="java.lang.AssertionError: Expected &lt;1&gt;, actual &lt;2&gt;." type="java.lang.AssertionError">
            java.lang.AssertionError: Expected &lt;1&gt;, actual &lt;2&gt;.
            	at com.example.BookmarksViewModelTest.stateIsInitiallyLoading(BookmarksViewModelTest.kt:66)
                </failure>
              </testcase>
            </testsuite>
            """.trimIndent(),
        )
        val failure = JunitXmlParser.parseProject(ParseOptions(project)).single()
        assertEquals(":feature:bookmarks:impl:testDemoDebugUnitTest", failure.task)
        assertEquals(66, failure.line)
        assertTrue(failure.hint!!.contains("expected and actual"))
    }

    @Test
    fun passingAssembleIgnoresLeftoverTestLintAndProblemsReports() {
        val project = tempDir()
        writeFailingTestXml(project)
        writeLintError(project)
        writeProblemsReport(project, ageMs = 60_000)
        val log = """
            > Task :app:assembleDemoDebug UP-TO-DATE
            BUILD SUCCESSFUL in 1s
        """.trimIndent()
        val report = build(project, log, exitCode = 0, tasks = listOf(":app:assembleDemoDebug"))
        assertEquals("success", report.status)
        assertTrue(report.failures.isEmpty(), report.failures.toString())
    }

    @Test
    fun requestedLintDoesNotReuseReportFromAnEarlierBuild() {
        val project = tempDir()
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText(
            """
            <manifest>
                <application
                    android:label="@string/missing_label" />
            </manifest>
            """.trimIndent() + "\n",
        )
        writeLintError(project)
        File(project, "app/build/reports/lint-results-debug.xml")
            .setLastModified(System.currentTimeMillis() - 60_000)
        writeFailingTestXml(project)
        File(project, "app/build/test-results/testDebugUnitTest/TEST-com.example.MathTest.xml")
            .setLastModified(System.currentTimeMillis() - 60_000)
        val log = """
            > Task :app:processDebugResources FAILED
            ERROR: ${manifest.absolutePath}:2:5-4:20: AAPT: error: resource string/missing_label not found.
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:processDebugResources'.
            BUILD FAILED in 1s
        """.trimIndent()
        val report = build(
            project,
            log,
            exitCode = 1,
            tasks = listOf(":app:assembleDebug", ":app:testDebugUnitTest", ":app:lintDebug"),
        )
        assertTrue(report.failures.none { it.kind == "lint" || it.kind == "test" }, report.failures.toString())
        val manifestFailure = report.failures.single { it.kind == "manifest" }
        assertEquals("app/src/main/AndroidManifest.xml", manifestFailure.file)
        assertEquals(3, manifestFailure.line)
        assertTrue(manifestFailure.message.contains("missing_label"))
    }

    @Test
    fun agpMissingResourceKeepsManifestFileAndLine() {
        val project = tempDir()
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest />")
        val log = captured("agp-aapt-missing-resource.txt").replace("/project", project.absolutePath)
        val report = build(project, log, exitCode = 1, tasks = listOf(":app:assembleDemoDebug"))
        val manifestFailure = report.failures.filter { it.kind == "manifest" }
        assertEquals(1, manifestFailure.size, report.failures.toString())
        assertEquals("app/src/main/AndroidManifest.xml", manifestFailure.single().file)
        assertEquals(31, manifestFailure.single().line)
        assertEquals(5, manifestFailure.single().column)
        assertTrue(manifestFailure.single().message.contains("abr_missing_resource"))
        assertTrue(report.failures.none { it.kind == "aapt" }, report.failures.toString())
    }

    @Test
    fun lintManifestErrorIsNotReportedAsAaptOrMergerFailure() {
        val project = tempDir()
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest />")
        val log = captured("lint-hardcoded-debug.txt").replace("/project", project.absolutePath)
        val report = build(project, log, exitCode = 1, tasks = listOf(":app:lintDemoDebug"))
        val lint = report.failures.filter { it.kind == "lint" }
        assertEquals(1, lint.size, report.failures.toString())
        assertEquals("HardcodedDebugMode", lint.single().ruleId)
        assertEquals("app/src/main/AndroidManifest.xml", lint.single().file)
        assertEquals(34, lint.single().line)
        assertTrue(report.failures.none { it.kind == "aapt" || it.kind == "manifest" }, report.failures.toString())
    }

    @Test
    fun hiltMissingBindingPointsAtTheRequestingViewModel() {
        val project = tempDir()
        val viewModel = File(project, "feature/foryou/impl/src/main/kotlin/com/example/feature/ForYouViewModel.kt")
        viewModel.parentFile.mkdirs()
        viewModel.writeText(
            """
            package com.example.feature
            class ForYouViewModel(
                private val abrMissing: AbrMissingBinding,
            )
            """.trimIndent() + "\n",
        )
        val log = captured("hilt-missing-binding.txt").replace("/project", project.absolutePath)
        val report = build(project, log, exitCode = 1, tasks = listOf(":app:assembleDemoDebug"))
        val compile = report.failures.single { it.kind == "compile" }
        assertEquals(
            "feature/foryou/impl/src/main/kotlin/com/example/feature/ForYouViewModel.kt",
            compile.file,
        )
        assertEquals(3, compile.line)
        assertTrue(compile.hint!!.contains("Hilt/Dagger"), compile.hint)
        assertTrue(compile.message.contains("AbrMissingBinding"))
    }

    private fun build(project: File, log: String, exitCode: Int, tasks: List<String>): AgentReport =
        ReportBuilder.build(
            projectDir = project,
            log = log,
            gradle = GradleRun(listOf("./gradlew"), exitCode, tasks),
            tasks = emptyList(),
            startedAt = java.time.Instant.now(),
            durationMs = 10,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )

    private fun captured(name: String): String =
        File(repoRoot, "src/test/resources/captured/$name").readText()

    private fun writeFailingTestXml(project: File) {
        val xml = File(project, "app/build/test-results/testDebugUnitTest/TEST-com.example.MathTest.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <testsuite name="com.example.MathTest" tests="1" failures="1">
              <testcase name="addsWrong" classname="com.example.MathTest">
                <failure message="expected:&lt;4&gt; but was:&lt;5&gt;">failed</failure>
              </testcase>
            </testsuite>
            """.trimIndent(),
        )
    }

    private fun writeLintError(project: File) {
        val xml = File(project, "app/build/reports/lint-results-debug.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <issues format="6">
              <issue id="HardcodedDebugMode" severity="Error" message="Avoid hardcoding the debug mode">
                <location file="${project.absolutePath}/app/src/main/AndroidManifest.xml" line="34" column="9"/>
              </issue>
            </issues>
            """.trimIndent(),
        )
    }

    private fun writeProblemsReport(project: File, ageMs: Long) {
        val report = File(project, "build/reports/problems/problems-report.html")
        report.parentFile.mkdirs()
        report.writeText(
            """
            <html><script>
            // begin-report-data
            {"diagnostics":[{"locations":[{"path":"app/src/main/java/Broken.java","line":4}],"problem":[{"text":"stale compiler problem"}],"severity":"ERROR","contextualLabel":"stale compiler problem","problemId":[{"name":"compilation","displayName":"compilation"}]}],"problemsReport":{"totalProblemCount":1}}
            // end-report-data
            </script></html>
            """.trimIndent(),
        )
        report.setLastModified(System.currentTimeMillis() - ageMs)
    }

    private fun tempDir(): File {
        val dir = File.createTempFile("abr-real", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
