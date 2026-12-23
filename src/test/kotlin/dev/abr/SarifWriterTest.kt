package dev.abr

import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SarifWriterTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sarifOutputMatchesOfficialSchemaAndMapsFailureFields() {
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
        val sarifFile = File(project, "build/agent-report.sarif")
        val code = AbrCli.run(
            arrayOf(
                "parse",
                "--from-log",
                log.absolutePath,
                "--project-dir",
                project.absolutePath,
                "--format",
                "sarif",
                "--out",
                sarifFile.absolutePath,
            ),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
        )
        assertEquals(1, code)
        assertTrue(sarifFile.isFile, "sarif report missing")
        val sarifText = sarifFile.readText()
        validateAgainstOfficialSchema(sarifText)

        val sarif = json.parseToJsonElement(sarifText).jsonObject
        assertEquals("2.1.0", sarif["version"]!!.jsonPrimitive.content)
        val run = sarif["runs"]!!.jsonArray.single().jsonObject
        assertEquals("abr", run["tool"]!!.jsonObject["driver"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val result = run["results"]!!.jsonArray.single().jsonObject
        assertEquals("compile", result["ruleId"]!!.jsonPrimitive.content)
        assertEquals("error", result["level"]!!.jsonPrimitive.content)
        assertTrue(result["message"]!!.jsonObject["text"]!!.jsonPrimitive.content.contains("type mismatch", ignoreCase = true))
        val physical = result["locations"]!!.jsonArray.single().jsonObject["physicalLocation"]!!.jsonObject
        assertEquals(
            "app/src/main/java/com/example/Broken.kt",
            physical["artifactLocation"]!!.jsonObject["uri"]!!.jsonPrimitive.content,
        )
        assertEquals(5, physical["region"]!!.jsonObject["startLine"]!!.jsonPrimitive.content.toInt())
        assertEquals(27, physical["region"]!!.jsonObject["startColumn"]!!.jsonPrimitive.content.toInt())
        val hint = result["properties"]!!.jsonObject["hint"]!!.jsonPrimitive.content
        assertTrue(hint.isNotBlank())
    }

    @Test
    fun bothFormatWritesJsonAndSarif() {
        val project = tempDir()
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: file://${project.absolutePath}/app/src/main/java/com/example/Broken.kt:5:27 Initializer type mismatch: expected 'Int', actual 'String'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        val jsonOut = File(project, "build/agent-report.json")
        val code = AbrCli.run(
            arrayOf(
                "parse",
                "--from-log",
                log.absolutePath,
                "--project-dir",
                project.absolutePath,
                "--format",
                "both",
                "--out",
                jsonOut.absolutePath,
            ),
            stdout = StringBuilder(),
            stderr = StringBuilder(),
        )
        assertEquals(1, code)
        assertTrue(jsonOut.isFile)
        val sarifOut = File(project, "build/agent-report.sarif")
        assertTrue(sarifOut.isFile, "both should write ${sarifOut.absolutePath}")
        validateAgainstOfficialSchema(sarifOut.readText())
        assertEquals("1.3", json.parseToJsonElement(jsonOut.readText()).jsonObject["schemaVersion"]!!.jsonPrimitive.content)
    }

    private fun validateAgainstOfficialSchema(sarifText: String) {
        val schemaStream = checkNotNull(javaClass.classLoader.getResourceAsStream("sarif/sarif-schema-2.1.0.json")) {
            "official SARIF 2.1.0 schema is missing from test resources"
        }
        val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V4)
        val schema = schemaStream.use { factory.getSchema(it) }
        val mapper = ObjectMapper()
        val errors = schema.validate(mapper.readTree(sarifText))
        assertTrue(errors.isEmpty(), errors.joinToString("\n") { it.message })
    }

    private fun tempDir(): File {
        val dir = File.createTempFile("abr-sarif", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
