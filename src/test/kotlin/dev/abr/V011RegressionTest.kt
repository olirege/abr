package dev.abr

import dev.abr.parsers.CompileParser
import dev.abr.parsers.GradleFailureParser
import dev.abr.parsers.JunitXmlParser
import dev.abr.parsers.LintParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class V011RegressionTest {
    @Test
    fun resourceXmlParseErrorHasAaptKindFileAndLine() {
        val project = tempProject()
        val drawable = File(project, "app/src/main/res/drawable/ic_mark.xml")
        drawable.parentFile.mkdirs()
        drawable.writeText("<vector>\n")
        val log = """
            > Task :app:mergeDebugResources FAILED
            [Fatal Error] ic_mark.xml:22:1: XML document structures must start and end within the same entity.
            * What went wrong:
            Execution failed for task ':app:mergeDebugResources'.
            > Resource compilation failed (Failed to compile resource file: ${drawable.absolutePath}: . Cause: javax.xml.stream.XMLStreamException: ParseError at [row,col]:[22,1]
              Message: XML document structures must start and end within the same entity.). Check logs for more details.
            BUILD FAILED
        """.trimIndent()
        val failures = GradleFailureParser.parse(log, ParseOptions(project), existing = emptyList())
        val aapt = failures.filter { it.kind == "aapt" }
        assertEquals(1, aapt.size, failures.toString())
        val first = aapt.single()
        assertEquals("app/src/main/res/drawable/ic_mark.xml", first.file)
        assertEquals(22, first.line)
    }

    @Test
    fun manifestAaptErrorUsesManifestKind() {
        val project = tempProject()
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest />\n")
        val log = """
            > Task :app:processDebugResources FAILED
            ERROR: ${manifest.absolutePath}:11:9-21:20: AAPT: error: 'singleTaskX' is incompatible with attribute launchMode (attr) enum [singleTask=2, standard=0].
            BUILD FAILED
        """.trimIndent()
        val report = ReportBuilder.build(
            projectDir = project,
            log = log,
            gradle = GradleRun(listOf("./gradlew"), 1, listOf(":app:assembleDebug")),
            tasks = emptyList(),
            startedAt = java.time.Instant.parse("2026-12-23T00:00:00Z"),
            durationMs = 12,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )
        val failure = report.failures.single()
        assertEquals("manifest", failure.kind)
        assertEquals("app/src/main/AndroidManifest.xml", failure.file)
        assertEquals(11, failure.line)
    }

    @Test
    fun missingResourceHintNamesNearbyDefinition() {
        val project = tempProject()
        val strings = File(project, "app/src/main/res/values/strings.xml")
        strings.parentFile.mkdirs()
        strings.writeText(
            """
            <resources>
                <string name="app_title">Example</string>
            </resources>
            """.trimIndent(),
        )
        File(project, "app/src/main/res/values/themes.xml").writeText(
            """
            <resources>
                <style name="AppTheme" parent="android:Theme.Material.NoActionBar" />
            </resources>
            """.trimIndent(),
        )
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText("""<manifest><application android:label="@string/app_name" /></manifest>""")
        val log = """
            > Task :app:processDebugResources FAILED
            ERROR: ${manifest.absolutePath}:1:1-1:70: AAPT: error: resource string/app_name (aka com.example.abr:string/app_name) not found.
            BUILD FAILED
        """.trimIndent()
        val failures = GradleFailureParser.parse(log, ParseOptions(project), existing = emptyList())
        val failure = failures.first { it.message.contains("app_name") }
        assertTrue(failure.hint!!.contains("app_title"), failure.hint)
    }

    @Test
    fun compileHintsCoverMissingPackageAndConstructorArity() {
        val missingPackage = Hints.forCompile("package WindowChrome does not exist")
        assertTrue(missingPackage.contains("import", ignoreCase = true), missingPackage)
        val constructor = Hints.forCompile("constructor BoardView in class BoardView cannot be applied to given types;")
        assertTrue(constructor.contains("constructor", ignoreCase = true), constructor)
        assertTrue(constructor.contains("argument", ignoreCase = true) || constructor.contains("parameter", ignoreCase = true), constructor)

        val log = """
            > Task :app:compileDebugJavaWithJavac FAILED
            /tmp/abr-v011/app/src/main/java/com/example/abr/MainActivity.java:13: error: package WindowChrome does not exist
                    getWindow().addFlags(WindowChrome.LayoutParams.FLAG_KEEP_SCREEN_ON);
            /tmp/abr-v011/app/src/main/java/com/example/abr/MainActivity.java:16: error: constructor BoardView in class BoardView cannot be applied to given types;
                    boardView = new BoardView();
            BUILD FAILED
        """.trimIndent()
        val failures = CompileParser.parse(log, ParseOptions(File("/tmp/abr-v011")))
        assertEquals(2, failures.size)
        assertTrue(failures[0].hint!!.contains("import", ignoreCase = true), failures[0].hint)
        assertTrue(failures[1].hint!!.contains("constructor", ignoreCase = true), failures[1].hint)
    }

    @Test
    fun lintExcerptKeepsPreviouslyDefinedLine() {
        val project = tempProject()
        val xml = File(project, "app/build/reports/lint-results-debug.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <issues format="6">
              <issue id="DuplicateDefinition" severity="Error" message="`android:windowFullscreen` has already been defined in this `&lt;style&gt;`">
                <location file="${project.absolutePath}/app/src/main/res/values/themes.xml" line="5" column="15"/>
                <location file="${project.absolutePath}/app/src/main/res/values/themes.xml" line="4" column="15" message="Previously defined here"/>
              </issue>
            </issues>
            """.trimIndent(),
        )
        val failure = LintParser.parseProject(ParseOptions(project), log = "").single()
        assertTrue(failure.rawExcerpt!!.contains("Previously defined here"), failure.rawExcerpt)
        assertTrue(failure.rawExcerpt!!.contains("themes.xml"), failure.rawExcerpt)
    }

    @Test
    fun lintConsoleExcerptKeepsPreviouslyDefinedLine() {
        val log = """
            > Task :app:lintDebug FAILED
            /tmp/abr-v011/app/src/main/res/values/themes.xml:5: Error: android:windowFullscreen has already been defined in this <style> [DuplicateDefinition]
                /tmp/abr-v011/app/src/main/res/values/themes.xml:4: Previously defined here
            BUILD FAILED
        """.trimIndent()
        val failure = LintParser.parseConsole(log, ParseOptions(File("/tmp/abr-v011"))).single()
        assertTrue(failure.rawExcerpt!!.contains("Previously defined here"), failure.rawExcerpt)
    }

    @Test
    fun testFailuresCollapseByClassAndMethodNotMessage() {
        val failures = listOf(
            Failure(
                kind = "test",
                file = "app/src/test/java/com/example/abr/AlphaTest.java",
                line = 10,
                message = "java.lang.AssertionError",
                className = "com.example.abr.AlphaTest",
                method = "firstCase",
            ),
            Failure(
                kind = "test",
                file = "app/src/test/java/com/example/abr/BetaTest.java",
                line = 20,
                message = "java.lang.AssertionError",
                className = "com.example.abr.BetaTest",
                method = "secondCase",
            ),
        )
        val report = AgentReport(
            status = "failure",
            projectDir = "/tmp/abr-v011",
            startedAt = "2026-12-23T00:00:00Z",
            durationMs = 10,
            gradle = GradleRun(listOf("./gradlew"), 1, listOf(":app:testDebugUnitTest")),
            summary = ReportSummary(failureCount = 2, kinds = mapOf("test" to 2)),
            failures = failures,
        )
        val compact = ReportCompact.compact(report, ReportLimits())
        assertEquals(2, compact.failures.size, compact.failures.toString())
        assertEquals(2, compact.summary.failureCount)
    }

    @Test
    fun testFailureRecordsProductionCauseFrame() {
        val project = tempProject()
        File(project, "app/src/test/java/com/example/abr/ClockTest.java").apply {
            parentFile.mkdirs()
            writeText("class ClockTest {}")
        }
        File(project, "app/src/main/java/com/example/abr/Clock.java").apply {
            parentFile.mkdirs()
            writeText("class Clock {}")
        }
        val xml = File(project, "app/build/test-results/testDebugUnitTest/TEST-com.example.abr.ClockTest.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.example.abr.ClockTest" tests="1" failures="1">
              <testcase name="clampsMinimum" classname="com.example.abr.ClockTest" time="0.01">
                <failure message="expected:&lt;25&gt; but was:&lt;500&gt;" type="java.lang.AssertionError">
            java.lang.AssertionError: expected:&lt;25&gt; but was:&lt;500&gt;
            	at org.junit.Assert.fail(Assert.java:89)
            	at com.example.abr.ClockTest.clampsMinimum(ClockTest.java:14)
            	at com.example.abr.Clock.clamp(Clock.java:48)
                </failure>
              </testcase>
            </testsuite>
            """.trimIndent(),
        )
        val failure = JunitXmlParser.parseProject(ParseOptions(project)).single()
        assertEquals("app/src/test/java/com/example/abr/ClockTest.java", failure.file)
        assertEquals(14, failure.line)
        assertEquals("app/src/main/java/com/example/abr/Clock.java", failure.causeFile)
        assertEquals(48, failure.causeLine)
    }

    @Test
    fun reportListsLaterSkippedTasks() {
        val project = tempProject()
        val report = ReportBuilder.build(
            projectDir = project,
            log = """
                > Task :app:compileDebugJavaWithJavac FAILED
                > Task :app:testDebugUnitTest SKIPPED
                > Task :app:lintDebug SKIPPED
                BUILD FAILED
            """.trimIndent(),
            gradle = GradleRun(
                listOf("./gradlew"),
                1,
                listOf(":app:assembleDebug", ":app:testDebugUnitTest", ":app:lintDebug"),
            ),
            tasks = listOf(
                RawTaskTiming(":app:compileDebugJavaWithJavac", "failed", 10, 20),
                RawTaskTiming(":app:testDebugUnitTest", "skipped", 20, 20),
                RawTaskTiming(":app:lintDebug", "skipped", 20, 20),
            ),
            startedAt = java.time.Instant.parse("2026-12-23T00:00:00Z"),
            durationMs = 20,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )
        val compact = ReportCompact.compact(report, ReportLimits())
        assertEquals(
            listOf(":app:lintDebug", ":app:testDebugUnitTest"),
            compact.summary.skippedTasks,
        )
        assertFalse(compact.summary.skippedTasks.isEmpty())
    }

    private fun tempProject(): File {
        val dir = File.createTempFile("abr-v011", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
