package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FixtureIntegrationTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val repoRoot = File(System.getProperty("abr.repoRoot") ?: System.getenv("ABR_REPO_ROOT") ?: ".")

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun passingFixtureSucceeds() {
        val report = runFixture("passing")
        assertEquals("success", report["status"]!!.jsonPrimitive.content)
        assertEquals(0, report["summary"]!!.jsonObject["failureCount"]!!.jsonPrimitive.content.toInt())
        assertTrue(report["failures"]!!.jsonArray.isEmpty())
        assertTrue(report["durationMs"]!!.jsonPrimitive.content.toLong() > 0)
        assertTrue(report["taskCounts"]!!.jsonObject["total"]!!.jsonPrimitive.content.toInt() > 0)
        assertTrue(report["tasks"] == null || report["tasks"]!!.jsonArray.isEmpty())
        val timings = File(report["projectDir"]!!.jsonPrimitive.content, "build/abr/timings.json")
        assertTrue(timings.isFile, "missing ${timings.absolutePath}")
        val timingTasks = json.parseToJsonElement(timings.readText()).jsonObject["tasks"]!!.jsonArray
        assertTrue(timingTasks.isNotEmpty())
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun kotlinCompileErrorIsReported() {
        val report = runFixture("kotlin-error", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val compile = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "compile" }
        assertTrue(compile.isNotEmpty(), report.toString())
        val first = compile.first()
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("MainActivity.kt"))
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("type mismatch", ignoreCase = true) ||
            first["message"]!!.jsonPrimitive.content.contains("String"))
        assertTrue(first["line"]!!.jsonPrimitive.content.toInt() > 0)
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun failingUnitTestIsReported() {
        val report = runFixture("failing-test", ":app:testDebugUnitTest")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val tests = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "test" }
        assertTrue(tests.isNotEmpty(), report.toString())
        val first = tests.first()
        assertEquals("addsWrong", first["method"]!!.jsonPrimitive.content)
        assertTrue(first["className"]!!.jsonPrimitive.content.endsWith("MathTest"))
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("MathTest.kt"))
        assertTrue(first["line"]!!.jsonPrimitive.content.toInt() > 0)
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("expected", ignoreCase = true) ||
            first["message"]!!.jsonPrimitive.content.contains("4"))
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun lintErrorIsReported() {
        val report = runFixture("lint-error", ":app:lintDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val lint = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "lint" }
        assertTrue(lint.isNotEmpty(), report.toString())
        val first = lint.first()
        assertEquals("NewApi", first["ruleId"]!!.jsonPrimitive.content)
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("MainActivity.kt"))
        assertTrue(first["line"]!!.jsonPrimitive.content.toInt() > 0)
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun kspErrorIsReported() {
        val report = runFixture("ksp-error", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val ksp = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "ksp" }
        assertTrue(ksp.isNotEmpty(), report.toString())
        val first = ksp.first()
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("Broken.kt"), first.toString())
        assertEquals(3, first["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("deliberate KSP failure"))
        assertTrue(first["task"]!!.jsonPrimitive.content.contains("ksp", ignoreCase = true))
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun kaptErrorIsReported() {
        val report = runFixture("kapt-error", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val kapt = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "kapt" }
        assertTrue(kapt.isNotEmpty(), report.toString())
        val first = kapt.first { it["file"] != null }
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("Broken.java"), first.toString())
        assertEquals(6, first["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("deliberate KAPT failure"))
        assertTrue(
            report["failures"]!!.jsonArray.none { it.jsonObject["kind"]!!.jsonPrimitive.content == "compile" },
            report.toString(),
        )
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun dexDuplicateIsReported() {
        val report = runFixture("dex-duplicate", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val dex = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "dex" }
        assertTrue(dex.isNotEmpty(), report.toString())
        val first = dex.first()
        assertEquals("com.example.dup.Shared", first["className"]!!.jsonPrimitive.content)
        assertTrue(
            first["message"]!!.jsonPrimitive.content.contains("defined multiple times") ||
                first["message"]!!.jsonPrimitive.content.contains("Duplicate class"),
            first.toString(),
        )
        assertTrue(first["hint"]!!.jsonPrimitive.content.contains("duplicate", ignoreCase = true))
        assertTrue(
            report["failures"]!!.jsonArray.none { it.jsonObject["kind"]!!.jsonPrimitive.content == "r8" },
            report.toString(),
        )
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun r8MissingClassIsReported() {
        val report = runFixture("r8-missing", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val r8 = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "r8" }
        assertTrue(r8.isNotEmpty(), report.toString())
        val missing = r8.first { it["message"]!!.jsonPrimitive.content.contains("Missing class") }
        assertEquals("com.missing.Gone", missing["className"]!!.jsonPrimitive.content)
        assertTrue(missing["hint"]!!.jsonPrimitive.content.contains("-dontwarn"))
        assertTrue(missing["task"]!!.jsonPrimitive.content.contains("minify", ignoreCase = true))
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    fun problemsReportFixtureIsParsed() {
        val source = File(repoRoot, "fixtures/problems-deprecation")
        assertTrue(source.isDirectory, "missing fixture $source")
        val work = Files.createTempDirectory("abr-fixture-problems-deprecation").toFile()
        source.copyRecursively(work, overwrite = true)
        copyWrapper(work)
        File(work, "gradlew").setExecutable(true)

        val stdout = StringBuilder()
        val code = AbrCli.run(
            arrayOf("run", "--include-warnings", "--project", work.absolutePath, "--", "bad"),
            stdout = stdout,
            stderr = System.err,
        )
        assertEquals(0, code, stdout.toString())
        val reportFile = File(work, "build/agent-report.json")
        assertTrue(reportFile.isFile, stdout.toString())
        val report = json.parseToJsonElement(reportFile.readText()).jsonObject
        assertTrue(
            File(work, "build/reports/problems/problems-report.html").isFile,
            "Gradle 8.13 should write a problems report",
        )
        val problems = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "gradle-problem" }
        assertTrue(problems.isNotEmpty(), report.toString())
        val first = problems.first { it["file"] != null && it["line"] != null }
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("build.gradle"), first.toString())
        assertEquals(3, first["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("Task.project"))
        assertEquals("warning", first["severity"]!!.jsonPrimitive.content)

        val logFile = File(work, "build/abr/gradle.log")
        val fromLogOut = File(work, "build/from-log-report.json")
        val parseCode = AbrCli.run(
            arrayOf(
                "parse",
                "--from-log",
                logFile.absolutePath,
                "--project-dir",
                work.absolutePath,
                "--include-warnings",
                "--out",
                fromLogOut.absolutePath,
            ),
            stdout = StringBuilder(),
            stderr = System.err,
        )
        assertEquals(0, parseCode)
        val fromLog = json.parseToJsonElement(fromLogOut.readText()).jsonObject
        val fromLogProblem = fromLog["failures"]!!.jsonArray.map { it.jsonObject }
            .first { it["kind"]!!.jsonPrimitive.content == "gradle-problem" }
        assertEquals(first["file"]!!.jsonPrimitive.content, fromLogProblem["file"]!!.jsonPrimitive.content)
        assertEquals(first["line"]!!.jsonPrimitive.content, fromLogProblem["line"]!!.jsonPrimitive.content)
        assertEquals(first["message"]!!.jsonPrimitive.content, fromLogProblem["message"]!!.jsonPrimitive.content)
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.MINUTES)
    fun javaCompileErrorFromProblemsReportIsMerged() {
        val source = File(repoRoot, "fixtures/problems-java-error")
        assertTrue(source.isDirectory, "missing fixture $source")
        val work = Files.createTempDirectory("abr-fixture-problems-java-error").toFile()
        source.copyRecursively(work, overwrite = true)
        copyWrapper(work)
        File(work, "gradlew").setExecutable(true)

        val stdout = StringBuilder()
        val code = AbrCli.run(
            arrayOf("run", "--project", work.absolutePath, "--", "compileJava"),
            stdout = stdout,
            stderr = System.err,
        )
        assertEquals(1, code, stdout.toString())
        assertTrue(
            File(work, "build/reports/problems/problems-report.html").isFile,
            "Gradle 8.13 should write Java compile errors to the problems report",
        )
        val report = json.parseToJsonElement(File(work, "build/agent-report.json").readText()).jsonObject
        val compile = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "compile" }
        assertTrue(compile.isNotEmpty(), report.toString())
        val first = compile.first { it["file"] != null && it["line"] != null }
        assertTrue(first["file"]!!.jsonPrimitive.content.endsWith("Broken.java"), first.toString())
        assertEquals(4, first["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("incompatible types"))
        assertTrue(
            compile.none { it["message"]!!.jsonPrimitive.content.contains("java.lang.String") },
            "problems-report wording should de-duplicate against the javac log message: $report",
        )
        assertEquals(1, compile.size, "repeated javac output should collapse to one failure: $report")

        val fromLogOut = File(work, "build/from-log-report.json")
        val parseCode = AbrCli.run(
            arrayOf(
                "parse",
                "--from-log",
                File(work, "build/abr/gradle.log").absolutePath,
                "--project-dir",
                work.absolutePath,
                "--out",
                fromLogOut.absolutePath,
            ),
            stdout = StringBuilder(),
            stderr = System.err,
        )
        assertEquals(1, parseCode)
        val fromLog = json.parseToJsonElement(fromLogOut.readText()).jsonObject
        val fromLogCompile = fromLog["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "compile" }
        assertTrue(fromLogCompile.any { it["file"]!!.jsonPrimitive.content.endsWith("Broken.java") && it["line"]!!.jsonPrimitive.content.toInt() == 4 })
        assertTrue(fromLogCompile.none { it["message"]!!.jsonPrimitive.content.contains("java.lang.String") }, fromLog.toString())
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun dependencyResolutionFailureIsReported() {
        val report = runFixture("dependency-missing", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val dependency = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "dependency" }
        assertTrue(dependency.isNotEmpty(), report.toString())
        assertTrue(
            dependency.any { it["message"]!!.jsonPrimitive.content.contains("com.example.abr:does-not-exist:9.9.9") },
            report.toString(),
        )
        assertTrue(dependency.any { it["task"]?.jsonPrimitive?.content?.contains("app") == true }, report.toString())
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun aaptMissingResourceIsReported() {
        val report = runFixture("aapt-missing-resource", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val aapt = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "aapt" }
        assertTrue(aapt.isNotEmpty(), report.toString())
        val first = aapt.first { it["file"] != null }
        assertEquals("app/src/main/res/layout/broken.xml", first["file"]!!.jsonPrimitive.content)
        assertEquals(5, first["line"]!!.jsonPrimitive.content.toInt())
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("missing_label"), first.toString())
        assertTrue(first["task"]!!.jsonPrimitive.content.contains("app"), first.toString())
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun multiModuleFailuresKeepTaskAndRelativePaths() {
        val report = runFixture(
            "multi-module-errors",
            ":app:compileDebugKotlin",
            ":lib:compileDebugKotlin",
        )
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val compile = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "compile" }
        val collapsed = compile.single()
        assertEquals(2, collapsed["count"]!!.jsonPrimitive.content.toInt())
        val locations = collapsed["locations"]!!.jsonArray.map { it.jsonObject["file"]!!.jsonPrimitive.content }
        assertTrue(locations.contains("app/src/main/java/com/example/abr/MainActivity.kt"), locations.toString())
        assertTrue(locations.contains("lib/src/main/java/com/example/lib/Broken.kt"), locations.toString())
        val failedTasks = report["tasks"]!!.jsonArray.map { it.jsonObject["path"]!!.jsonPrimitive.content }
        assertTrue(failedTasks.contains(":app:compileDebugKotlin"), failedTasks.toString())
        assertTrue(failedTasks.contains(":lib:compileDebugKotlin"), failedTasks.toString())
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun configurationCacheProjectIsReused() {
        assumeTrue(sdkAvailable(), "ANDROID_HOME or ANDROID_SDK_ROOT is required for fixture tests")
        val source = File(repoRoot, "fixtures/configuration-cache")
        assertTrue(source.isDirectory, "missing fixture $source")
        val work = Files.createTempDirectory("abr-fixture-configuration-cache").toFile()
        source.copyRecursively(work, overwrite = true)
        copyWrapper(work)
        writeLocalProperties(work)
        File(work, "gradlew").setExecutable(true)

        fun runOnce(): kotlinx.serialization.json.JsonObject {
            val stdout = StringBuilder()
            val code = AbrCli.run(
                arrayOf("run", "--project", work.absolutePath, "--", ":app:assembleDebug"),
                stdout = stdout,
                stderr = System.err,
            )
            assertEquals(0, code, stdout.toString())
            val reportFile = File(work, "build/agent-report.json")
            assertTrue(reportFile.isFile, stdout.toString())
            return json.parseToJsonElement(reportFile.readText()).jsonObject
        }

        val first = runOnce()
        assertEquals("success", first["status"]!!.jsonPrimitive.content)
        val command = first["gradle"]!!.jsonObject["command"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(command.none { it == "--no-configuration-cache" }, command.toString())
        val firstTimings = File(work, "build/abr/timings.json")
        assertTrue(firstTimings.isFile)
        assertTrue(
            json.parseToJsonElement(firstTimings.readText()).jsonObject["tasks"]!!.jsonArray
                .any { it.jsonObject["durationMs"]!!.jsonPrimitive.content.toLong() >= 0 },
        )

        val second = runOnce()
        assertEquals("success", second["status"]!!.jsonPrimitive.content)
        val log = File(work, "build/abr/gradle.log").readText()
        assertTrue(
            log.contains("Reusing configuration cache") || log.contains("Configuration cache entry reused"),
            log.takeLast(1500),
        )
        assertTrue(second["taskCounts"]!!.jsonObject["total"]!!.jsonPrimitive.content.toInt() > 0, second.toString())
        val secondTimings = json.parseToJsonElement(File(work, "build/abr/timings.json").readText()).jsonObject
        assertTrue(secondTimings["tasks"]!!.jsonArray.any { it.jsonObject["durationMs"] != null })
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.MINUTES)
    fun manifestMergerErrorIsReported() {
        val report = runFixture("manifest-merger", ":app:assembleDebug")
        assertEquals("failure", report["status"]!!.jsonPrimitive.content)
        val manifests = report["failures"]!!.jsonArray.map { it.jsonObject }
            .filter { it["kind"]!!.jsonPrimitive.content == "manifest" }
        assertTrue(manifests.isNotEmpty(), report.toString())
        val joined = manifests.joinToString("\n") { it["message"]!!.jsonPrimitive.content }
        assertTrue(
            joined.contains("minSdk", ignoreCase = true) || joined.contains("merger", ignoreCase = true),
            joined,
        )
    }

    private fun runFixture(name: String, vararg tasks: String): kotlinx.serialization.json.JsonObject {
        assumeTrue(sdkAvailable(), "ANDROID_HOME or ANDROID_SDK_ROOT is required for fixture tests")
        val source = File(repoRoot, "fixtures/$name")
        assertTrue(source.isDirectory, "missing fixture $source")
        val work = Files.createTempDirectory("abr-fixture-$name").toFile()
        source.copyRecursively(work, overwrite = true)
        copyWrapper(work)
        writeLocalProperties(work)
        File(work, "gradlew").setExecutable(true)

        val requested = if (tasks.isEmpty()) {
            arrayOf(":app:assembleDebug", ":app:testDebugUnitTest", ":app:lintDebug")
        } else {
            tasks.toList().toTypedArray()
        }
        val args = mutableListOf("run", "--project", work.absolutePath, "--")
        args.addAll(requested)
        val stdout = StringBuilder()
        val code = AbrCli.run(args.toTypedArray(), stdout = stdout, stderr = System.err)
        val reportFile = File(work, "build/agent-report.json")
        assertTrue(reportFile.isFile, "report missing. stdout=$stdout code=$code log=${File(work, "build/abr/gradle.log").takeIf { it.exists() }?.readText()?.takeLast(4000)}")
        val report = json.parseToJsonElement(reportFile.readText()).jsonObject
        if (name == "passing") {
            assertEquals(0, code, stdout.toString() + reportFile.readText())
        } else {
            assertEquals(1, code, stdout.toString() + reportFile.readText())
        }
        // Keep a copy of the last failing-style report for docs if needed.
        val artifactDir = File(repoRoot, "build/fixture-reports")
        artifactDir.mkdirs()
        reportFile.copyTo(File(artifactDir, "$name-agent-report.json"), overwrite = true)
        assertFromLogMatches(work, report)
        return report
    }

    private fun assertFromLogMatches(work: File, live: kotlinx.serialization.json.JsonObject) {
        val logFile = File(work, "build/abr/gradle.log")
        assertTrue(logFile.isFile, "missing captured Gradle log $logFile")
        val out = File(work, "build/from-log-report.json")
        val stdout = StringBuilder()
        val code = AbrCli.run(
            arrayOf(
                "parse",
                "--from-log",
                logFile.absolutePath,
                "--project-dir",
                work.absolutePath,
                "--out",
                out.absolutePath,
            ),
            stdout = stdout,
            stderr = System.err,
        )
        assertTrue(out.isFile, "from-log report missing. stdout=$stdout code=$code")
        val parsed = json.parseToJsonElement(out.readText()).jsonObject
        assertEquals("log", parsed["source"]!!.jsonPrimitive.content)
        assertEquals(live["status"]!!.jsonPrimitive.content, parsed["status"]!!.jsonPrimitive.content)
        assertEquals(failureKeys(live), failureKeys(parsed), "from-log failures diverged from live report\nlive=$live\nfromLog=$parsed")
        assertTrue(parsed["taskCounts"]!!.jsonObject["total"]!!.jsonPrimitive.content.toInt() > 0, parsed.toString())
        val tasks = parsed["tasks"]?.jsonArray.orEmpty()
        assertTrue(tasks.all { it.jsonObject["durationMs"] is kotlinx.serialization.json.JsonNull }, parsed.toString())
        if (parsed["status"]!!.jsonPrimitive.content == "failure") {
            assertTrue(tasks.isNotEmpty(), parsed.toString())
        }
        logFile.copyTo(File(repoRoot, "build/fixture-reports/${work.name}-gradle.log"), overwrite = true)
    }

    private fun failureKeys(report: kotlinx.serialization.json.JsonObject): List<String> =
        report["failures"]!!.jsonArray.map { element ->
            val failure = element.jsonObject
            listOf(
                failure["kind"]!!.jsonPrimitive.content,
                failure["file"]?.jsonPrimitive?.content.orEmpty(),
                failure["line"]?.jsonPrimitive?.content.orEmpty(),
                failure["message"]!!.jsonPrimitive.content,
            ).joinToString("|")
        }.sorted()

    private fun copyWrapper(work: File) {
        val wrapperSrc = File(repoRoot, "gradle/wrapper")
        val gradlew = File(repoRoot, "gradlew")
        assertTrue(wrapperSrc.isDirectory && gradlew.isFile, "tool Gradle wrapper is required")
        File(work, "gradle/wrapper").mkdirs()
        File(wrapperSrc, "gradle-wrapper.jar").copyTo(File(work, "gradle/wrapper/gradle-wrapper.jar"), overwrite = true)
        File(wrapperSrc, "gradle-wrapper.properties").copyTo(File(work, "gradle/wrapper/gradle-wrapper.properties"), overwrite = true)
        gradlew.copyTo(File(work, "gradlew"), overwrite = true)
        File(repoRoot, "gradlew.bat").takeIf { it.exists() }?.copyTo(File(work, "gradlew.bat"), overwrite = true)
    }

    private fun writeLocalProperties(work: File) {
        val sdk = sdkDir() ?: return
        File(work, "local.properties").writeText("sdk.dir=${sdk.absolutePath}\n")
    }

    private fun sdkAvailable(): Boolean = sdkDir() != null

    private fun sdkDir(): File? {
        val candidates = listOfNotNull(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
        )
        return candidates.map { File(it) }.firstOrNull { File(it, "platforms").isDirectory }
    }
}
