package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

object ProblemsReportParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val quotedPath = Regex("""'([^']+)'""")
    private val compilerDiagnostic = Regex("""^.+\.(?:java|kt|kts):(\d+):\s+(?:error|warning):\s+(.*)$""")

    fun parseProject(options: ParseOptions, notBeforeEpochMs: Long? = null): List<Failure> {
        val reports = findReports(options.projectDir).filter { report ->
            notBeforeEpochMs == null || report.lastModified() >= notBeforeEpochMs
        }
        if (reports.isEmpty()) return emptyList()
        return reports.flatMap { parseReport(it, options) }
    }

    fun parseReport(file: File, options: ParseOptions): List<Failure> {
        if (!file.isFile) return emptyList()
        val payload = extractPayload(file) ?: return emptyList()
        val root = try {
            json.parseToJsonElement(payload)
        } catch (_: Exception) {
            return emptyList()
        }
        val diagnostics = diagnosticsOf(root)
        return diagnostics.mapNotNull { diagnostic ->
            toFailure(diagnostic, options)
        }.filter { failure ->
            failure.severity == "error" || options.includeWarnings
        }
    }

    fun merge(existing: List<Failure>, problems: List<Failure>): List<Failure> {
        val kept = mutableListOf<Failure>()
        for (problem in problems) {
            val duplicate = existing.any { sameLocationAndMessage(it, problem) } ||
                kept.any { sameLocationAndMessage(it, problem) }
            if (!duplicate) kept += problem
        }
        return kept
    }

    internal fun extractPayload(file: File): String? {
        val text = file.readText()
        if (file.extension.equals("json", ignoreCase = true)) return text
        val start = text.indexOf("begin-report-data")
        val end = text.indexOf("end-report-data")
        if (start < 0 || end < 0 || end <= start) return null
        val body = text.substring(start + "begin-report-data".length, end)
            .substringAfter('\n')
            .substringBeforeLast("//")
            .trim()
        return body.takeIf { it.startsWith("{") || it.startsWith("[") }
    }

    private fun findReports(projectDir: File): List<File> {
        if (!projectDir.isDirectory) return emptyList()
        val preferred = listOf(
            File(projectDir, "build/reports/problems/problems-report.html"),
            File(projectDir, "build/reports/problems-report.html"),
            File(projectDir, "build/reports/problems/problems.json"),
            File(projectDir, "build/reports/problems/problems-report.json"),
        ).filter { it.isFile }
        if (preferred.isNotEmpty()) return preferred
        return projectDir.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".gradle" }
            .filter { file ->
                file.isFile && (
                    file.name == "problems-report.html" ||
                        file.name == "problems.json" ||
                        file.name == "problems-report.json"
                    )
            }
            .toList()
    }

    private fun diagnosticsOf(root: JsonElement): List<JsonObject> {
        val obj = root as? JsonObject ?: return emptyList()
        val diagnostics = obj["diagnostics"] as? JsonArray ?: return emptyList()
        return diagnostics.mapNotNull { it as? JsonObject }
    }

    private fun toFailure(diagnostic: JsonObject, options: ParseOptions): Failure? {
        val problemText = structuredText(diagnostic["problem"])
        val details = structuredText(diagnostic["problemDetails"])
        val label = diagnostic["contextualLabel"]?.jsonPrimitive?.contentOrNull
        // Prefer the compiler line when Gradle repeats it in problemDetails.
        // The contextual label can rewrite types (`java.lang.String` vs `String`),
        // which would otherwise survive the file+line+message de-duplication.
        val message = compilerMessage(details)
            ?: label?.takeIf { it.isNotBlank() }
            ?: details.lineSequence().firstOrNull { it.isNotBlank() }
            ?: problemText.takeIf { it.isNotBlank() }
            ?: return null
        val severityRaw = diagnostic["severity"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val severity = if (severityRaw.equals("ERROR", ignoreCase = true) ||
            severityRaw.equals("FAILURE", ignoreCase = true)
        ) {
            "error"
        } else {
            "warning"
        }
        val locations = diagnostic["locations"] as? JsonArray ?: JsonArray(emptyList())
        val fileLocation = locations.mapNotNull { it as? JsonObject }
            .firstOrNull { it["path"] != null || it["file"] != null }
        val task = locations.mapNotNull { it as? JsonObject }
            .firstNotNullOfOrNull { it["taskPath"]?.jsonPrimitive?.contentOrNull }
        val rawPath = fileLocation?.get("path")?.jsonPrimitive?.contentOrNull
            ?: fileLocation?.get("file")?.jsonPrimitive?.contentOrNull
        val file = normalizeProblemPath(rawPath, options)
        val line = fileLocation?.get("line")?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
        val column = fileLocation?.get("column")?.jsonPrimitive?.intOrNull?.takeIf { it >= 0 }
        val ids = problemIds(diagnostic["problemId"])
        val kind = mapKind(ids, problemText, message)
        val solution = structuredText(diagnostic["solutions"])
        val hint = solution.ifBlank {
            diagnostic["documentationLink"]?.jsonPrimitive?.contentOrNull?.let {
                "See $it"
            } ?: Hints.forGradleProblem(message)
        }
        return Failure(
            kind = kind,
            severity = severity,
            task = task,
            file = file,
            line = line,
            column = column,
            message = message,
            hint = hint,
            rawExcerpt = Paths.excerpt(listOfNotNull(problemText.takeIf { it.isNotBlank() }, message, details.takeIf { it.isNotBlank() })),
            ruleId = ids.lastOrNull(),
        )
    }

    private fun mapKind(ids: List<String>, problemText: String, message: String): String {
        val haystack = (ids + problemText + message).joinToString(" ").lowercase()
        return when {
            "configuration-cache" in haystack || "configuration cache" in haystack -> "configuration"
            "java compilation" in haystack || "compilation error" in haystack -> "compile"
            "dependency" in haystack || "could not resolve" in haystack -> "dependency"
            else -> "gradle-problem"
        }
    }

    private fun problemIds(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> item["name"]?.jsonPrimitive?.contentOrNull
                    ?: item["displayName"]?.jsonPrimitive?.contentOrNull
                else -> null
            }
        }
    }

    private fun structuredText(element: JsonElement?): String {
        if (element == null) return ""
        return when (element) {
            is JsonPrimitive -> element.contentOrNull.orEmpty()
            is JsonArray -> element.joinToString("") { structuredText(it) }
            is JsonObject -> {
                element["text"]?.let { structuredText(it) }
                    ?: element["message"]?.let { structuredText(it) }
                    ?: element.values.joinToString("") { structuredText(it) }
            }
        }.trim()
    }

    private fun normalizeProblemPath(raw: String?, options: ParseOptions): String? {
        if (raw.isNullOrBlank()) return null
        val extracted = quotedPath.find(raw)?.groupValues?.get(1) ?: raw
        return Paths.normalizeFile(extracted, options.projectDir) ?: extracted
    }

    private fun sameLocationAndMessage(left: Failure, right: Failure): Boolean {
        if (normalize(left.message) != normalize(right.message)) return false
        if (left.file.isNullOrBlank() || right.file.isNullOrBlank()) return false
        if (left.line == null || right.line == null) return false
        return left.file == right.file && left.line == right.line
    }

    private fun normalize(message: String): String =
        message.lowercase().replace(Regex("""\s+"""), " ").trim()

    private fun compilerMessage(details: String): String? {
        for (line in details.lineSequence()) {
            val match = compilerDiagnostic.matchEntire(line.trim()) ?: continue
            val message = match.groupValues[2].trim()
            if (message.isNotEmpty()) return message
        }
        return null
    }
}
