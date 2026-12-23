package dev.abr

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

object McpTools {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val taskPattern = Regex("^:?[A-Za-z][A-Za-z0-9_-]*(?::[A-Za-z0-9_.-]+)*$")

    fun definitions(): JsonArray = buildJsonArray {
        add(tool(
            "run_build",
            "Run Gradle tasks in an Android project and return the compact abr 1.3 report. Only ./gradlew from projectDir is executed.",
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("required", buildJsonArray { add(JsonPrimitive("projectDir")); add(JsonPrimitive("tasks")) })
                put("properties", buildJsonObject {
                    put("projectDir", stringProp("Android project root. It must exist and contain a Gradle wrapper."))
                    put("tasks", buildJsonObject {
                        put("type", "array")
                        put("minItems", 1)
                        put("description", "Gradle task names such as :app:assembleDebug. Flags and shell syntax are rejected.")
                        put("items", buildJsonObject { put("type", "string") })
                    })
                    put("maxFailures", intProp("Maximum collapsed failures to keep. Default 20. 0 keeps every failure."))
                    put("includeWarnings", boolProp("Include compile, lint, and problems-report warnings."))
                    put("timings", boolProp("Include the full per-task timing list in the returned report."))
                })
            },
        ))
        add(tool(
            "parse_log",
            "Build the compact abr report from a Gradle log file or log text. Does not rebuild.",
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("properties", buildJsonObject {
                    put("logPath", stringProp("Path to a Gradle console log."))
                    put("logText", stringProp("Gradle console log text. Use this or logPath, not both."))
                    put("projectDir", stringProp("Android project root used to resolve files. Defaults to the current directory."))
                    put("maxFailures", intProp("Maximum collapsed failures to keep. Default 20. 0 keeps every failure."))
                    put("includeWarnings", boolProp("Include warnings parsed from the log."))
                })
            },
        ))
        add(tool(
            "get_failure",
            "Return one failure from the last abr report, with a longer rawExcerpt for drill-down.",
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("required", buildJsonArray { add(JsonPrimitive("projectDir")); add(JsonPrimitive("index")) })
                put("properties", buildJsonObject {
                    put("projectDir", stringProp("Android project root that already has build/agent-report.json."))
                    put("index", intProp("Zero-based index into the last report's failures array."))
                })
            },
        ))
        add(tool(
            "get_timings",
            "Return the slowest tasks from build/abr/timings.json.",
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("required", buildJsonArray { add(JsonPrimitive("projectDir")) })
                put("properties", buildJsonObject {
                    put("projectDir", stringProp("Android project root that already has build/abr/timings.json."))
                    put("limit", intProp("How many slowest tasks to return. Default 10."))
                })
            },
        ))
    }

    fun call(name: String, arguments: JsonObject, timeoutMs: Long, stderr: Appendable): JsonObject {
        return try {
            val payload = when (name) {
                "run_build" -> runBuild(arguments, timeoutMs, stderr)
                "parse_log" -> parseLog(arguments, stderr)
                "get_failure" -> getFailure(arguments)
                "get_timings" -> getTimings(arguments)
                else -> return toolError("Unknown tool: $name")
            }
            toolResult(payload, isError = false)
        } catch (ex: IllegalArgumentException) {
            toolError(ex.message ?: "Invalid arguments")
        } catch (ex: Exception) {
            stderr.appendLine("abr mcp: ${ex.message}")
            toolError(ex.message ?: "Tool failed")
        }
    }

    private fun runBuild(arguments: JsonObject, timeoutMs: Long, stderr: Appendable): JsonObject {
        val project = requireProject(arguments.string("projectDir"))
        val tasks = arguments["tasks"]?.jsonArray?.map { it.jsonPrimitive.content }
            ?: throw IllegalArgumentException("tasks is required")
        if (tasks.isEmpty()) throw IllegalArgumentException("tasks must not be empty")
        tasks.forEach { task ->
            if (!taskPattern.matches(task)) {
                throw IllegalArgumentException("Unsafe Gradle task name: $task")
            }
        }
        val args = mutableListOf("run", "--project", project.absolutePath)
        arguments.int("maxFailures")?.let { args += listOf("--max-failures", it.toString()) }
        if (arguments.bool("includeWarnings") == true) args += "--include-warnings"
        if (arguments.bool("timings") == true) args += "--timings"
        args += "--"
        args += tasks
        val stdout = StringBuilder()
        val code = AbrCli.run(args.toTypedArray(), stdout = stdout, stderr = stderr, timeoutMs = timeoutMs)
        if (code == 2 || code == 3) {
            throw IllegalStateException(stderrTail(stdout) ?: "abr run failed with exit $code")
        }
        return readReport(project)
    }

    private fun parseLog(arguments: JsonObject, stderr: Appendable): JsonObject {
        val project = requireProject(arguments.string("projectDir") ?: ".")
        val logPath = arguments.string("logPath")
        val logText = arguments.string("logText")
        if (logPath.isNullOrBlank() == logText.isNullOrBlank()) {
            throw IllegalArgumentException("Provide exactly one of logPath or logText")
        }
        if (logText != null && logText.length > 8_000_000) {
            throw IllegalArgumentException("logText is larger than 8 MB")
        }
        val args = mutableListOf("parse", "--project-dir", project.absolutePath)
        arguments.int("maxFailures")?.let { args += listOf("--max-failures", it.toString()) }
        if (arguments.bool("includeWarnings") == true) args += "--include-warnings"
        val stdout = StringBuilder()
        val code = if (logText != null) {
            AbrCli.run(
                (args + listOf("--from-log", "-")).toTypedArray(),
                stdout = stdout,
                stderr = stderr,
                stdin = logText.byteInputStream(),
            )
        } else {
            val logFile = File(logPath!!)
            if (!logFile.isFile) throw IllegalArgumentException("Log file does not exist: $logPath")
            AbrCli.run(
                (args + listOf("--from-log", logFile.absolutePath)).toTypedArray(),
                stdout = stdout,
                stderr = stderr,
            )
        }
        if (code == 2 || code == 3) {
            throw IllegalStateException("abr parse failed with exit $code")
        }
        return readReport(project)
    }

    private fun getFailure(arguments: JsonObject): JsonObject {
        val project = requireProject(arguments.string("projectDir"))
        val index = arguments.int("index") ?: throw IllegalArgumentException("index is required")
        if (index < 0) throw IllegalArgumentException("index must be >= 0")
        val failures = readFailures(project)
        if (index >= failures.size) {
            throw IllegalArgumentException("index $index is out of range; the last report has ${failures.size} failures")
        }
        val failure = failures[index]
        val excerpt = drilldownExcerpt(project, failure) ?: failure.rawExcerpt
        val encoded = json.encodeToJsonElement(Failure.serializer(), failure.copy(rawExcerpt = excerpt)).jsonObject
        return encoded
    }

    private fun getTimings(arguments: JsonObject): JsonObject {
        val project = requireProject(arguments.string("projectDir"))
        val limit = (arguments.int("limit") ?: 10).coerceIn(1, 100)
        val timingsFile = File(project, "build/abr/timings.json")
        if (!timingsFile.isFile) throw IllegalArgumentException("No timings file at ${timingsFile.absolutePath}")
        val root = json.parseToJsonElement(timingsFile.readText()).jsonObject
        val tasks = root["tasks"]?.jsonArray.orEmpty().map { it.jsonObject }
        val slowest = tasks.sortedWith(
            compareByDescending<JsonObject> { it["durationMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: -1L }
                .thenBy { it["path"]?.jsonPrimitive?.content.orEmpty() },
        ).take(limit)
        return buildJsonObject {
            put("projectDir", project.absolutePath)
            put("limit", limit)
            put("taskCount", tasks.size)
            put("tasks", JsonArray(slowest))
        }
    }

    private fun readFailures(project: File): List<Failure> {
        val drilldown = File(project, "build/abr/failures.json")
        if (drilldown.isFile) {
            return json.decodeFromString(ListSerializer(Failure.serializer()), drilldown.readText())
        }
        val report = File(project, "build/agent-report.json")
        if (!report.isFile) throw IllegalArgumentException("No abr report in ${project.absolutePath}")
        return json.decodeFromString(AgentReport.serializer(), report.readText()).failures
    }

    private fun drilldownExcerpt(project: File, failure: Failure): String? {
        val logFile = File(project, "build/abr/gradle.log")
        if (!logFile.isFile) return null
        val lines = logFile.readLines()
        val needles = listOfNotNull(
            failure.message.takeIf { it.isNotBlank() },
            failure.file?.let { file -> failure.line?.let { "$file:$it" } ?: file },
        )
        val index = lines.indexOfFirst { line -> needles.any { needle -> needle.length >= 8 && line.contains(needle) } }
        if (index < 0) return null
        val start = (index - 2).coerceAtLeast(0)
        val window = lines.subList(start, minOf(lines.size, start + DRILLDOWN_EXCERPT_MAX_LINES))
        return ReportCompact.capExcerpt(window.joinToString("\n"), DRILLDOWN_EXCERPT_MAX_LINES, DRILLDOWN_EXCERPT_MAX_BYTES)
    }

    private fun readReport(project: File): JsonObject {
        val report = File(project, "build/agent-report.json")
        if (!report.isFile) throw IllegalStateException("abr did not write ${report.absolutePath}")
        return json.parseToJsonElement(report.readText()).jsonObject
    }

    fun requireProject(raw: String?): File {
        if (raw.isNullOrBlank()) throw IllegalArgumentException("projectDir is required")
        val dir = File(raw).canonicalFile
        if (!dir.isDirectory) throw IllegalArgumentException("Project directory does not exist: $raw")
        val wrapper = File(dir, "gradlew")
        if (!wrapper.isFile) throw IllegalArgumentException("Project directory has no Gradle wrapper: ${dir.absolutePath}")
        return dir
    }

    private fun tool(name: String, description: String, schema: JsonObject): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", schema)
    }

    private fun stringProp(description: String) = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun intProp(description: String) = buildJsonObject {
        put("type", "integer")
        put("description", description)
    }

    private fun boolProp(description: String) = buildJsonObject {
        put("type", "boolean")
        put("description", description)
    }

    private fun toolResult(payload: JsonObject, isError: Boolean): JsonObject = buildJsonObject {
        put("content", buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", shortSummary(payload, isError))
            })
        })
        put("structuredContent", payload)
        put("isError", isError)
    }

    private fun shortSummary(payload: JsonObject, isError: Boolean): String {
        if (isError) {
            return payload["error"]?.jsonPrimitive?.contentOrNull ?: "abr tool error"
        }
        val status = payload["status"]?.jsonPrimitive?.contentOrNull
        val count = payload["summary"]?.jsonObject?.get("failureCount")?.jsonPrimitive?.contentOrNull
        return when {
            status != null && count != null -> "abr $status: $count failure(s). Full report is in structuredContent."
            payload["kind"] != null -> "abr failure detail. Full object is in structuredContent."
            payload["tasks"] != null -> "abr timings. Full object is in structuredContent."
            else -> "abr result is in structuredContent."
        }
    }

    private fun toolError(message: String): JsonObject = toolResult(
        buildJsonObject { put("error", message) },
        isError = true,
    )

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull

    private fun stderrTail(stdout: StringBuilder): String? =
        stdout.toString().lineSequence().lastOrNull { it.isNotBlank() }
}
