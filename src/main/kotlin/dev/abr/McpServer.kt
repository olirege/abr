package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

object McpServer {
    const val LATEST_PROTOCOL_VERSION = "2026-07-28"
    const val LATEST_HANDSHAKE_VERSION = "2025-11-25"
    private val handshakeVersions = listOf(
        LATEST_HANDSHAKE_VERSION,
        "2025-06-18",
        "2025-03-26",
        "2024-11-05",
    )
    private val supportedVersions = listOf(LATEST_PROTOCOL_VERSION) + handshakeVersions
    private val json = Json { ignoreUnknownKeys = true }

    fun run(
        args: Array<String>,
        stdin: InputStream,
        stdout: Appendable,
        stderr: Appendable,
    ): Int {
        val timeoutMs = parseTimeout(args) ?: return 2.also {
            stderr.appendLine("abr: invalid mcp arguments")
        }
        stderr.appendLine("abr mcp: stdio server ready, timeout ${timeoutMs}ms, protocol $LATEST_PROTOCOL_VERSION")
        val reader = BufferedReader(InputStreamReader(stdin, StandardCharsets.UTF_8))
        var initialized = false
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val message = try {
                json.parseToJsonElement(line).jsonObject
            } catch (ex: Exception) {
                stderr.appendLine("abr mcp: invalid JSON: ${ex.message}")
                write(stdout, error(JsonNull, -32700, "Parse error"))
                continue
            }
            val method = message["method"]?.jsonPrimitive?.contentOrNull
            val id = message["id"]
            if (method == null) {
                if (id != null) write(stdout, error(id, -32600, "Invalid request"))
                continue
            }
            if (id == null) {
                if (method == "notifications/initialized") initialized = true
                continue
            }
            val params = message["params"] as? JsonObject
            val requested = requestedVersion(params)
            val response = try {
                if (requested != null && requested !in supportedVersions) {
                    unsupportedVersion(id, requested)
                } else {
                    handle(method, id, params, initialized, timeoutMs, stderr)
                }
            } catch (ex: Exception) {
                stderr.appendLine("abr mcp: ${ex.message}")
                error(id, -32603, ex.message ?: "Internal error")
            }
            if (method == "initialize") initialized = true
            write(stdout, response)
        }
        return 0
    }

    private fun handle(
        method: String,
        id: kotlinx.serialization.json.JsonElement,
        params: JsonObject?,
        initialized: Boolean,
        timeoutMs: Long,
        stderr: Appendable,
    ): JsonObject {
        val modern = requestedVersion(params) == LATEST_PROTOCOL_VERSION
        if (!initialized && !modern && method != "initialize" && method != "server/discover" && method != "ping") {
            return error(id, -32002, "Server not initialized")
        }
        return when (method) {
            "initialize" -> result(id, initializeResult(params))
            "server/discover" -> result(id, discoverResult())
            "ping" -> result(id, buildJsonObject {})
            "tools/list" -> result(id, buildJsonObject {
                put("tools", McpTools.definitions())
                put("ttlMs", 60_000)
                put("cacheScope", "private")
            })
            "tools/call" -> {
                val name = params?.get("name")?.jsonPrimitive?.contentOrNull
                    ?: return error(id, -32602, "tools/call requires name")
                val arguments = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                if (McpTools.definitions().none { it.jsonObject["name"]?.jsonPrimitive?.content == name }) {
                    return error(id, -32602, "Unknown tool: $name")
                }
                result(id, McpTools.call(name, arguments, timeoutMs, stderr))
            }
            else -> error(id, -32601, "Method not found: $method")
        }
    }

    private fun initializeResult(params: JsonObject?): JsonObject {
        val requested = params?.get("protocolVersion")?.jsonPrimitive?.contentOrNull
        val negotiated = if (requested != null && requested in handshakeVersions) requested else LATEST_HANDSHAKE_VERSION
        return buildJsonObject {
            put("protocolVersion", negotiated)
            put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
            put("serverInfo", serverInfo())
            put("instructions", instructions())
        }
    }

    private fun discoverResult(): JsonObject = buildJsonObject {
        put("supportedVersions", buildJsonArray { supportedVersions.forEach { add(JsonPrimitive(it)) } })
        put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
        put("_meta", buildJsonObject { put("io.modelcontextprotocol/serverInfo", serverInfo()) })
        put("instructions", instructions())
        put("ttlMs", 60_000)
        put("cacheScope", "private")
    }

    private fun serverInfo(): JsonObject = buildJsonObject {
        put("name", TOOL_NAME)
        put("version", TOOL_VERSION)
    }

    private fun instructions(): String =
        "Run Android Gradle tasks with run_build, or summarize an existing log with parse_log. Use get_failure to inspect one failure and get_timings to see the slowest tasks."

    private fun requestedVersion(params: JsonObject?): String? {
        val meta = params?.get("_meta") as? JsonObject ?: return null
        return meta["io.modelcontextprotocol/protocolVersion"]?.jsonPrimitive?.contentOrNull
    }

    private fun parseTimeout(args: Array<String>): Long? {
        var seconds = System.getenv("ABR_MCP_TIMEOUT")?.toLongOrNull() ?: 600L
        var i = 1
        while (i < args.size) {
            when (args[i]) {
                "--timeout" -> {
                    val value = args.getOrNull(++i)?.toLongOrNull() ?: return null
                    if (value < 1) return null
                    seconds = value
                }
                else -> return null
            }
            i++
        }
        return seconds * 1000
    }

    private fun result(id: kotlinx.serialization.json.JsonElement, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", JsonObject(mapOf("resultType" to JsonPrimitive("complete")) + result))
    }

    private fun unsupportedVersion(id: kotlinx.serialization.json.JsonElement, requested: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject {
            put("code", -32022)
            put("message", "Unsupported protocol version")
            put("data", buildJsonObject {
                put("supported", buildJsonArray { supportedVersions.forEach { add(JsonPrimitive(it)) } })
                put("requested", requested)
            })
        })
    }

    private fun error(id: kotlinx.serialization.json.JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }

    private fun write(stdout: Appendable, message: JsonObject) {
        stdout.append(message.toString())
        stdout.append('\n')
        if (stdout is java.io.Flushable) stdout.flush()
        if (stdout === System.out) System.out.flush()
    }
}
