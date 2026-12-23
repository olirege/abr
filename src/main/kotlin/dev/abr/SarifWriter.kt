package dev.abr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

object SarifWriter {
    private val json = Json { prettyPrint = true }

    fun encode(report: AgentReport): String = json.encodeToString(JsonObject.serializer(), toSarif(report))

    fun toSarif(report: AgentReport): JsonObject {
        val kinds = report.failures.map { it.kind }.distinct().sorted()
        val rules = buildJsonArray {
            for (kind in kinds) {
                add(
                    buildJsonObject {
                        put("id", kind)
                        put(
                            "shortDescription",
                            buildJsonObject { put("text", "abr $kind failure") },
                        )
                    },
                )
            }
        }
        val results = buildJsonArray {
            for (failure in report.failures) {
                add(resultOf(failure, report.projectDir))
            }
        }
        return buildJsonObject {
            put("version", "2.1.0")
            put(
                "runs",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put(
                                "tool",
                                buildJsonObject {
                                    put(
                                        "driver",
                                        buildJsonObject {
                                            put("name", TOOL_NAME)
                                            put("version", TOOL_VERSION)
                                            put("rules", rules)
                                        },
                                    )
                                },
                            )
                            put("results", results)
                        },
                    )
                },
            )
        }
    }

    private fun resultOf(failure: Failure, projectDir: String): JsonObject = buildJsonObject {
        put("ruleId", failure.kind)
        put("level", if (failure.severity == "warning") "warning" else "error")
        put("message", buildJsonObject { put("text", failure.message) })
        locationOf(failure, projectDir)?.let { put("locations", JsonArray(listOf(it))) }
        put(
            "properties",
            buildJsonObject {
                put("kind", failure.kind)
                failure.hint?.let { put("hint", it) }
                failure.task?.let { put("task", it) }
                failure.ruleId?.let { put("ruleId", it) }
                failure.className?.let { put("className", it) }
                failure.method?.let { put("method", it) }
            },
        )
    }

    private fun locationOf(failure: Failure, projectDir: String): JsonObject? {
        val file = failure.file?.takeIf { it.isNotBlank() } ?: return null
        val uri = relativeUri(file, projectDir)
        return buildJsonObject {
            put(
                "physicalLocation",
                buildJsonObject {
                    put("artifactLocation", buildJsonObject { put("uri", uri) })
                    if (failure.line != null || failure.column != null) {
                        put(
                            "region",
                            buildJsonObject {
                                failure.line?.takeIf { it >= 1 }?.let { put("startLine", it) }
                                failure.column?.takeIf { it >= 1 }?.let { put("startColumn", it) }
                            },
                        )
                    }
                },
            )
        }
    }

    private fun relativeUri(file: String, projectDir: String): String {
        val normalized = file.replace('\\', '/')
        val root = File(projectDir).absolutePath.replace('\\', '/')
        val relative = when {
            normalized.startsWith("$root/") -> normalized.removePrefix("$root/")
            else -> normalized
        }
        return relative.removePrefix("./")
    }
}
