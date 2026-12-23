package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val repoRoot = File(System.getProperty("abr.repoRoot") ?: System.getenv("ABR_REPO_ROOT") ?: ".")

    @Test
    @Timeout(value = 8, unit = TimeUnit.MINUTES)
    fun initializeListAndCallAgainstPassingAndFailingFixtures() {
        assumeTrue(sdkAvailable(), "ANDROID_HOME or ANDROID_SDK_ROOT is required for MCP fixture tests")
        val passing = prepareFixture("passing")
        val failing = prepareFixture("kotlin-error")
        McpClient.start().use { client ->
            val initialized = client.request(
                1,
                "initialize",
                buildJsonObject {
                    put("protocolVersion", "2025-11-25")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", "abr-test")
                        put("version", "0")
                    })
                },
            )
            assertEquals("2025-11-25", initialized["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
            assertEquals("complete", initialized["result"]!!.jsonObject["resultType"]!!.jsonPrimitive.content)
            assertTrue(initialized["result"]!!.jsonObject["capabilities"]!!.jsonObject.containsKey("tools"))
            client.notify("notifications/initialized")

            val discovered = client.request(
                20,
                "server/discover",
                buildJsonObject {
                    put("_meta", buildJsonObject {
                        put("io.modelcontextprotocol/protocolVersion", "2026-07-28")
                    })
                },
            )["result"]!!.jsonObject
            assertEquals("complete", discovered["resultType"]!!.jsonPrimitive.content)
            assertTrue(discovered["supportedVersions"]!!.jsonArray.any { it.jsonPrimitive.content == "2026-07-28" })
            assertEquals(
                "abr",
                discovered["_meta"]!!.jsonObject["io.modelcontextprotocol/serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content,
            )

            val listed = client.request(2, "tools/list", buildJsonObject {})
            val names = listed["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertEquals(listOf("run_build", "parse_log", "get_failure", "get_timings"), names)
            listed["result"]!!.jsonObject["tools"]!!.jsonArray.forEach { tool ->
                val schema = tool.jsonObject["inputSchema"]!!.jsonObject
                assertEquals("object", schema["type"]!!.jsonPrimitive.content)
                assertTrue(tool.jsonObject["description"]!!.jsonPrimitive.content.isNotBlank())
            }

            val passCall = client.call(
                3,
                "run_build",
                buildJsonObject {
                    put("projectDir", passing.absolutePath)
                    put("tasks", json.parseToJsonElement("""[":app:assembleDebug"]"""))
                },
            )
            val passResult = passCall["result"]!!.jsonObject
            assertEquals("false", passResult["isError"]!!.jsonPrimitive.content)
            val passReport = passResult["structuredContent"]!!.jsonObject
            assertEquals("1.3", passReport["schemaVersion"]!!.jsonPrimitive.content)
            assertEquals("gradle", passReport["source"]!!.jsonPrimitive.content)
            assertEquals("success", passReport["status"]!!.jsonPrimitive.content)
            assertEquals(0, passReport["summary"]!!.jsonObject["failureCount"]!!.jsonPrimitive.content.toInt())

            val failCall = client.call(
                4,
                "run_build",
                buildJsonObject {
                    put("projectDir", failing.absolutePath)
                    put("tasks", json.parseToJsonElement("""[":app:assembleDebug"]"""))
                },
            )
            val failResult = failCall["result"]!!.jsonObject
            assertEquals("false", failResult["isError"]!!.jsonPrimitive.content)
            val failReport = failResult["structuredContent"]!!.jsonObject
            assertEquals("gradle", failReport["source"]!!.jsonPrimitive.content)
            assertEquals("failure", failReport["status"]!!.jsonPrimitive.content)
            assertTrue(failReport["summary"]!!.jsonObject["failureCount"]!!.jsonPrimitive.content.toInt() >= 1)
            val failure = failReport["failures"]!!.jsonArray.first().jsonObject
            assertEquals("compile", failure["kind"]!!.jsonPrimitive.content)
            assertTrue(failure["file"]!!.jsonPrimitive.content.endsWith("MainActivity.kt"))

            val detail = client.call(
                5,
                "get_failure",
                buildJsonObject {
                    put("projectDir", failing.absolutePath)
                    put("index", 0)
                },
            )["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals("compile", detail["kind"]!!.jsonPrimitive.content)
            val excerpt = detail["rawExcerpt"]!!.jsonPrimitive.content
            assertTrue(excerpt.contains("MainActivity.kt"), excerpt)
            assertTrue(excerpt.toByteArray().size <= DRILLDOWN_EXCERPT_MAX_BYTES + 3)

            val timings = client.call(
                6,
                "get_timings",
                buildJsonObject {
                    put("projectDir", failing.absolutePath)
                    put("limit", 3)
                },
            )["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertTrue(timings["tasks"]!!.jsonArray.isNotEmpty())
            assertTrue(timings["tasks"]!!.jsonArray.size <= 3)

            val parsed = client.call(
                7,
                "parse_log",
                buildJsonObject {
                    put("projectDir", failing.absolutePath)
                    put("logPath", File(failing, "build/abr/gradle.log").absolutePath)
                },
            )["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals("failure", parsed["status"]!!.jsonPrimitive.content)

            val unsupported = client.request(
                9,
                "tools/list",
                buildJsonObject {
                    put("_meta", buildJsonObject {
                        put("io.modelcontextprotocol/protocolVersion", "1900-01-01")
                    })
                },
            )
            assertEquals("-32022", unsupported["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)

            val rejected = client.call(
                8,
                "run_build",
                buildJsonObject {
                    put("projectDir", passing.absolutePath)
                    put("tasks", json.parseToJsonElement("""["assembleDebug; rm -rf /"]"""))
                },
            )["result"]!!.jsonObject
            assertEquals("true", rejected["isError"]!!.jsonPrimitive.content)

            client.assertStdoutIsJsonRpc()
        }
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.MINUTES)
    fun toolResultKeepsCompactReportOnceAndStaysSmall() {
        val project = Files.createTempDirectory("abr-mcp-parse").toFile()
        File(project, "gradlew").writeText("#!/bin/sh\n")
        File(project, "gradlew").setExecutable(true)
        val log = File(project, "gradle.log")
        log.writeText(
            """
            > Task :app:compileDebugKotlin FAILED
            e: file://${project.absolutePath}/app/src/main/java/com/example/abr/Broken.kt:5:27 Initializer type mismatch: expected 'Int', actual 'String'.
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:compileDebugKotlin'.
            BUILD FAILED in 1s
            """.trimIndent(),
        )
        File(project, "app/src/main/java/com/example/abr/Broken.kt").apply {
            parentFile.mkdirs()
            writeText("fun broken() {}")
        }
        McpClient.start().use { client ->
            client.request(
                1,
                "initialize",
                buildJsonObject {
                    put("protocolVersion", "2025-11-25")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", "abr-test")
                        put("version", "0")
                    })
                },
            )
            client.notify("notifications/initialized")
            val call = client.call(
                2,
                "parse_log",
                buildJsonObject {
                    put("projectDir", project.absolutePath)
                    put("logPath", log.absolutePath)
                },
            )
            val result = call["result"]!!.jsonObject
            val text = result["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
            val structured = result["structuredContent"]!!.jsonObject
            assertEquals("failure", structured["status"]!!.jsonPrimitive.content)
            assertFalse(text.contains("\"schemaVersion\""), text)
            assertFalse(text.contains("\"failures\""), text)
            val structuredBytes = structured.toString().toByteArray().size
            val resultBytes = result.toString().toByteArray().size
            assertTrue(
                resultBytes <= structuredBytes + 400,
                "MCP result was $resultBytes bytes; structured report was $structuredBytes bytes",
            )
            assertTrue(text.length < 200, text)
        }
    }

    @Test
    @Timeout(value = 8, unit = TimeUnit.MINUTES)
    fun secondRunBuildReusesDaemonAndJvm() {
        assumeTrue(sdkAvailable(), "ANDROID_HOME or ANDROID_SDK_ROOT is required for MCP fixture tests")
        val passing = prepareFixture("passing")
        McpClient.start().use { client ->
            client.request(
                1,
                "initialize",
                buildJsonObject {
                    put("protocolVersion", "2025-11-25")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject {
                        put("name", "abr-test")
                        put("version", "0")
                    })
                },
            )
            client.notify("notifications/initialized")
            val args = buildJsonObject {
                put("projectDir", passing.absolutePath)
                put("tasks", json.parseToJsonElement("""[":app:assembleDebug"]"""))
            }
            val firstStarted = System.nanoTime()
            val first = client.call(2, "run_build", args)["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            val firstMs = (System.nanoTime() - firstStarted) / 1_000_000
            assertEquals("success", first["status"]!!.jsonPrimitive.content)
            val secondStarted = System.nanoTime()
            val second = client.call(3, "run_build", args)["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            val secondMs = (System.nanoTime() - secondStarted) / 1_000_000
            assertEquals("success", second["status"]!!.jsonPrimitive.content)
            val secondLog = File(passing, "build/abr/gradle.log").readText()
            assertFalse(secondLog.contains("Starting a Gradle Daemon"), secondLog.take(400))
            assertTrue(
                secondMs < firstMs,
                "second MCP run_build took ${secondMs}ms; first took ${firstMs}ms",
            )
        }
    }

    private fun prepareFixture(name: String): File {
        val source = File(repoRoot, "fixtures/$name")
        assertTrue(source.isDirectory, "missing fixture $source")
        val work = Files.createTempDirectory("abr-mcp-$name").toFile()
        source.copyRecursively(work, overwrite = true)
        File(work, "build").deleteRecursively()
        File(work, ".gradle").deleteRecursively()
        File(work, "app/build").deleteRecursively()
        val sdk = sdkDir() ?: error("Android SDK missing")
        File(work, "local.properties").writeText("sdk.dir=${sdk.absolutePath}\n")
        File(work, "gradlew").setExecutable(true)
        return work
    }

    private fun sdkAvailable(): Boolean = sdkDir() != null

    private fun sdkDir(): File? {
        val candidates = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"))
        return candidates.map { File(it) }.firstOrNull { File(it, "platforms").isDirectory }
    }
}

private class McpClient private constructor(private val process: Process) : AutoCloseable {
    private val reader = BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8))
    private val stdoutLines = mutableListOf<String>()
    private val json = Json { ignoreUnknownKeys = true }

    fun request(id: Int, method: String, params: JsonObject): JsonObject {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            },
        )
        return readResponse(id)
    }

    fun call(id: Int, name: String, arguments: JsonObject): JsonObject =
        request(
            id,
            "tools/call",
            buildJsonObject {
                put("name", name)
                put("arguments", arguments)
            },
        )

    fun notify(method: String) {
        send(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
            },
        )
    }

    fun assertStdoutIsJsonRpc() {
        stdoutLines.forEach { line ->
            val message = json.parseToJsonElement(line).jsonObject
            assertEquals("2.0", message["jsonrpc"]!!.jsonPrimitive.content)
            assertTrue(message.containsKey("id"), line)
        }
    }

    private fun send(message: JsonObject) {
        process.outputStream.write((message.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
        process.outputStream.flush()
    }

    private fun readResponse(id: Int): JsonObject {
        val deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(4)
        while (System.currentTimeMillis() < deadline) {
            if (!reader.ready() && !process.isAlive) break
            val line = reader.readLine() ?: break
            stdoutLines += line
            val message = json.parseToJsonElement(line).jsonObject
            if (message["id"]?.jsonPrimitive?.content == id.toString()) return message
        }
        val stderr = process.errorStream.bufferedReader().readText()
        error("No MCP response for id $id. stdout=$stdoutLines stderr=$stderr")
    }

    override fun close() {
        process.outputStream.close()
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
            process.destroyForcibly()
        }
    }

    companion object {
        fun start(): McpClient {
            val java = File(System.getProperty("java.home"), "bin/java").absolutePath
            val process = ProcessBuilder(
                java,
                "-cp",
                System.getProperty("java.class.path"),
                "dev.abr.MainKt",
                "mcp",
                "--timeout",
                "180",
            ).redirectError(ProcessBuilder.Redirect.PIPE).start()
            return McpClient(process)
        }
    }
}
