package dev.abr

import dev.abr.parsers.ProblemsReportParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProblemsReportParserTest {
    @Test
    fun parsesEmbeddedGradle813ConfigurationCacheProblem() {
        val project = tempDir()
        val report = File(project, "build/reports/problems/problems-report.html")
        report.parentFile.mkdirs()
        report.writeText(
            """
            <html><script>
            function configurationCacheProblems() { return (
            // begin-report-data
            {"diagnostics":[{"locations":[{"path":"build file 'build.gradle'","line":3},{"taskPath":":bad"}],"problem":[{"text":"invocation of 'Task.project' at execution time is unsupported."}],"severity":"ERROR","contextualLabel":"invocation of 'Task.project' at execution time is unsupported.","documentationLink":"https://docs.gradle.org/8.13/userguide/configuration_cache.html#config_cache:requirements:use_project_during_execution","problemId":[{"name":"configuration-cache","displayName":"configuration cache validation"},{"name":"invocation-of-task-project-at-execution-time-is-unsupported","displayName":"invocation of 'Task.project' at execution time is unsupported."}]}],"problemsReport":{"totalProblemCount":1}}
            // end-report-data
            );}
            </script></html>
            """.trimIndent(),
        )
        val failure = ProblemsReportParser.parseProject(ParseOptions(project)).single()
        assertEquals("configuration", failure.kind)
        assertEquals("error", failure.severity)
        assertEquals("build.gradle", failure.file)
        assertEquals(3, failure.line)
        assertEquals(":bad", failure.task)
        assertTrue(failure.message.contains("Task.project"))
    }

    @Test
    fun mapsJavaCompilationProblemAndHonorsWarningFlag() {
        val project = tempDir()
        val source = File(project, "src/main/java/demo/Broken.java")
        source.parentFile.mkdirs()
        source.writeText("class Broken {}")
        val report = File(project, "build/reports/problems/problems-report.html")
        report.parentFile.mkdirs()
        report.writeText(
            """
            // begin-report-data
            {"diagnostics":[
              {"locations":[{"path":"${source.absolutePath.replace("\\", "/")}","line":3,"column":33}],"problem":[{"text":"Java compilation error"}],"severity":"ERROR","contextualLabel":"incompatible types: java.lang.String cannot be converted to int"},
              {"locations":[{"path":"build file 'build.gradle'","line":4}],"problem":[{"text":"Invocation of Task.project at execution time has been deprecated."}],"severity":"WARNING","problemId":[{"name":"deprecation","displayName":"Deprecation"}]}
            ]}
            // end-report-data
            """.trimIndent(),
        )
        val errors = ProblemsReportParser.parseProject(ParseOptions(project))
        assertEquals(1, errors.size)
        assertEquals("compile", errors.single().kind)
        assertEquals(3, errors.single().line)
        assertTrue(errors.single().file!!.endsWith("Broken.java"))

        val all = ProblemsReportParser.parseProject(ParseOptions(project, includeWarnings = true))
        assertEquals(2, all.size)
        assertTrue(all.any { it.kind == "gradle-problem" && it.severity == "warning" })
    }

    @Test
    fun usesCompilerDiagnosticSoJavaErrorsDedupeAgainstTheLog() {
        val project = tempDir()
        val source = File(project, "src/main/java/demo/Broken.java")
        source.parentFile.mkdirs()
        source.writeText("class Broken {}")
        val report = File(project, "build/reports/problems/problems-report.html")
        report.parentFile.mkdirs()
        report.writeText(
            """
            // begin-report-data
            {"diagnostics":[{"locations":[{"path":"${source.absolutePath.replace("\\", "/")}","line":3,"column":13}],"problem":[{"text":"Java compilation error"}],"severity":"ERROR","problemDetails":[{"text":"${source.absolutePath.replace("\\", "/")}:3: error: incompatible types: String cannot be converted to int\n    int n = \"no\";\n            ^"}],"contextualLabel":"incompatible types: java.lang.String cannot be converted to int","problemId":[{"name":"java","displayName":"Java compilation"},{"name":"compiler-err-prob-found-req","displayName":"Java compilation error"}]}]}
            // end-report-data
            """.trimIndent(),
        )
        val problem = ProblemsReportParser.parseProject(ParseOptions(project)).single()
        assertEquals("compile", problem.kind)
        assertEquals("incompatible types: String cannot be converted to int", problem.message)
        assertEquals(3, problem.line)

        val fromLog = Failure(
            kind = "compile",
            file = problem.file,
            line = 3,
            message = "incompatible types: String cannot be converted to int",
        )
        assertTrue(ProblemsReportParser.merge(listOf(fromLog), listOf(problem)).isEmpty())
    }

    @Test
    fun dropsProblemAlreadyFoundFromLog() {
        val existing = Failure(
            kind = "configuration",
            file = "build.gradle",
            line = 3,
            message = "invocation of 'Task.project' at execution time is unsupported.",
        )
        val problem = existing.copy(kind = "gradle-problem")
        val merged = ProblemsReportParser.merge(listOf(existing), listOf(problem))
        assertTrue(merged.isEmpty())
    }

    private fun tempDir(): File {
        val dir = File.createTempFile("abr-problems", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
