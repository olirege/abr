package dev.abr

import dev.abr.parsers.GradleFailureParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GradleFailureParserTest {
    @Test
    fun parsesManifestMergerMinSdkConflict() {
        val project = File.createTempFile("abr", "proj").apply { delete(); mkdirs() }
        val manifest = File(project, "app/src/main/AndroidManifest.xml")
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest />")
        val log = """
            > Task :app:processDebugMainManifest FAILED
            ${project.absolutePath}/app/src/main/AndroidManifest.xml Error:
            	uses-sdk:minSdkVersion 21 cannot be smaller than version 26 declared in library [:lib]

            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:processDebugMainManifest'.
            > Manifest merger failed with multiple errors, see logs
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
        val manifests = report.failures.filter { it.kind == "manifest" }
        assertEquals(1, manifests.size)
        val merger = manifests.single()
        assertTrue(merger.message.contains("minSdkVersion"))
        assertEquals("app/src/main/AndroidManifest.xml", merger.file)
        assertTrue(merger.hint!!.contains("minSdk"))
    }

    @Test
    fun parsesMissingDependency() {
        val log = """
            FAILURE: Build failed with an exception.
            * What went wrong:
            Could not resolve all files for configuration ':app:debugCompileClasspath'.
            > Could not find com.example:missing-lib:1.0.0.
        """.trimIndent()
        val failures = GradleFailureParser.parse(log, ParseOptions(File("/tmp/abr-project")), existing = emptyList())
        assertTrue(failures.any { it.kind == "dependency" })
        assertTrue(failures.any { it.message.contains("missing-lib") || it.message.contains("Could not") })
    }

    @Test
    fun resolvesAgpResourceLinkPathToProjectFile() {
        val project = File.createTempFile("abr", "proj").apply { delete(); mkdirs() }
        val layout = File(project, "app/src/main/res/layout/broken.xml")
        layout.parentFile.mkdirs()
        layout.writeText("<TextView />")
        val log = """
            > Task :app:processDebugResources FAILED
            * What went wrong:
            Execution failed for task ':app:processDebugResources'.
            > Android resource linking failed
              com.example.abr.app-main-6:/layout/broken.xml:5: error: resource string/missing_label (aka com.example.abr:string/missing_label) not found.
              error: failed linking file resources.
            BUILD FAILED
        """.trimIndent()
        val failures = GradleFailureParser.parse(log, ParseOptions(project), existing = emptyList())
        val aapt = failures.filter { it.kind == "aapt" }
        assertTrue(aapt.isNotEmpty(), failures.toString())
        val first = aapt.first { it.file != null }
        assertEquals("app/src/main/res/layout/broken.xml", first.file)
        assertEquals(5, first.line)
        assertTrue(first.message.contains("missing_label"))
    }

    @Test
    fun fallsBackToGenericGradleFailure() {
        val log = """
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:mysteryTask'.
            > Something exploded
            BUILD FAILED
        """.trimIndent()
        val report = ReportBuilder.build(
            projectDir = File("/tmp/abr-project"),
            log = log,
            gradle = GradleRun(listOf("./gradlew"), 1, listOf(":app:mysteryTask")),
            tasks = emptyList(),
            startedAt = java.time.Instant.parse("2026-12-23T00:00:00Z"),
            durationMs = 12,
            logFile = "build/abr/gradle.log",
            includeWarnings = false,
        )
        assertEquals("failure", report.status)
        assertEquals("gradle", report.failures.single().kind)
        assertEquals(":app:mysteryTask", report.failures.single().task)
    }
}
