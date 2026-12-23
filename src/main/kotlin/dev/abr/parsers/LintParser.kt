package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

object LintParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val consoleLint = Regex(
        """^(?:file://)?(.+?):(\d+)(?::(\d+))?:\s+(Error|Fatal|Warning):\s+(.*?)(?:\s+\[([^\]]+)\])?\s*$""",
    )

    fun parseProject(options: ParseOptions, log: String, notBeforeEpochMs: Long? = null): List<Failure> {
        val xml = findReports(options.projectDir, ".xml", notBeforeEpochMs) { name ->
            name.startsWith("lint-results") && name.endsWith(".xml")
        }.flatMap { parseXml(it, options) }
        val sarif = findReports(options.projectDir, ".sarif", notBeforeEpochMs) { name ->
            name.endsWith(".sarif") && (name.contains("lint") || name.contains("detekt"))
        }.flatMap { parseSarif(it, options) }
        val fromFiles = (xml + sarif).distinctBy { key(it) }
        if (fromFiles.isNotEmpty()) return fromFiles
        val console = parseConsole(log, options)
        if (console.isNotEmpty()) return console
        return parseSummary(log)
    }

    fun parseXml(file: File, options: ParseOptions): List<Failure> {
        if (!file.isFile) return emptyList()
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val doc = factory.newDocumentBuilder().parse(file)
        val issues = doc.getElementsByTagName("issue")
        val failures = mutableListOf<Failure>()
        val task = inferLintTask(file, options.projectDir)
        for (i in 0 until issues.length) {
            val issue = issues.item(i) as Element
            val severityRaw = issue.getAttribute("severity")
            val severity = when (severityRaw.lowercase()) {
                "fatal", "error" -> "error"
                else -> "warning"
            }
            if (severity != "error" && !options.includeWarnings) continue
            val locations = issue.getElementsByTagName("location")
            val location = locations.item(0) as? Element
            val ruleId = issue.getAttribute("id").ifBlank { null }
            val message = issue.getAttribute("message").ifBlank { issue.getAttribute("summary") }
            val excerpt = mutableListOf(ruleId?.let { "[$it] $message" } ?: message)
            for (index in 1 until locations.length) {
                val extra = locations.item(index) as? Element ?: continue
                val extraMessage = extra.getAttribute("message").ifBlank { "Previously defined here" }
                val extraFile = Paths.normalizeFile(extra.getAttribute("file"), options.projectDir) ?: extra.getAttribute("file")
                val extraLine = extra.getAttribute("line")
                excerpt += listOfNotNull(extraFile, extraLine.takeIf { it.isNotBlank() }?.let { "line $it" }, extraMessage).joinToString(": ")
            }
            failures += Failure(
                kind = "lint",
                severity = severity,
                task = task,
                file = Paths.normalizeFile(location?.getAttribute("file"), options.projectDir),
                line = location?.getAttribute("line")?.toIntOrNull(),
                column = location?.getAttribute("column")?.toIntOrNull(),
                message = message,
                hint = Hints.forLint(ruleId, message),
                rawExcerpt = Paths.excerpt(excerpt),
                ruleId = ruleId,
            )
        }
        return failures
    }

    fun parseSarif(file: File, options: ParseOptions): List<Failure> {
        if (!file.isFile) return emptyList()
        val root = json.parseToJsonElement(file.readText()).jsonObject
        val runs = root["runs"] as? JsonArray ?: return emptyList()
        val failures = mutableListOf<Failure>()
        val task = inferLintTask(file, options.projectDir)
        for (runElem in runs) {
            val run = runElem.jsonObject
            val rules = ruleLevels(run)
            val results = run["results"] as? JsonArray ?: continue
            for (resultElem in results) {
                val result = resultElem.jsonObject
                val ruleId = result["ruleId"]?.jsonPrimitive?.contentOrNull
                val level = resolveLevel(result, ruleId, rules)
                val severity = if (level == "error") "error" else "warning"
                if (severity != "error" && !options.includeWarnings) continue
                val message = result["message"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    ?: result["message"]?.jsonPrimitive?.contentOrNull
                    ?: ruleId
                    ?: "Lint issue"
                val location = firstLocation(result)
                failures += Failure(
                    kind = "lint",
                    severity = severity,
                    task = task,
                    file = Paths.normalizeFile(location?.file, options.projectDir),
                    line = location?.line,
                    column = location?.column,
                    message = message,
                    hint = Hints.forLint(ruleId, message),
                    rawExcerpt = Paths.excerpt(listOfNotNull(ruleId?.let { "[$it] $message" } ?: message)),
                    ruleId = ruleId,
                )
            }
        }
        return failures
    }

    fun parseConsole(log: String, options: ParseOptions): List<Failure> {
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        val lines = log.lineSequence().toList()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            CompileParser.taskPath(line)?.let { currentTask = it }
            val match = consoleLint.matchEntire(line.trim())
            if (match != null) {
                val severityRaw = match.groupValues[4]
                val severity = if (severityRaw.equals("Warning", ignoreCase = true)) "warning" else "error"
                if (severity == "error" || options.includeWarnings) {
                    val ruleId = match.groupValues[6].ifBlank { null }
                    val message = match.groupValues[5].trim()
                    val excerpt = mutableListOf(line.trim())
                    val next = lines.getOrNull(index + 1)?.trim().orEmpty()
                    if (next.contains("Previously defined here")) {
                        excerpt += next
                    }
                    failures += Failure(
                        kind = "lint",
                        severity = severity,
                        task = currentTask,
                        file = Paths.normalizeFile(match.groupValues[1], options.projectDir),
                        line = match.groupValues[2].toIntOrNull(),
                        column = match.groupValues[3].toIntOrNull(),
                        message = message,
                        hint = Hints.forLint(ruleId, message),
                        rawExcerpt = Paths.excerpt(excerpt),
                        ruleId = ruleId,
                    )
                }
            }
            index++
        }
        return failures
    }

    fun parseSummary(log: String): List<Failure> {
        val match = Regex("""Lint found (\d+) errors?""", RegexOption.IGNORE_CASE).find(log) ?: return emptyList()
        val count = match.groupValues[1]
        val message = "Lint found $count error${if (count == "1") "" else "s"}"
        return listOf(
            Failure(
                kind = "lint",
                message = message,
                hint = "Lint XML/SARIF was not available. Open the lint report named in the Gradle log for file and line details.",
                rawExcerpt = Paths.excerpt(listOf(match.value)),
            ),
        )
    }

    private data class Loc(val file: String?, val line: Int?, val column: Int?)

    private fun firstLocation(result: JsonObject): Loc? {
        val locations = result["locations"] as? JsonArray ?: return null
        val physical = locations.firstOrNull()?.jsonObject?.get("physicalLocation")?.jsonObject ?: return null
        val uri = physical["artifactLocation"]?.jsonObject?.get("uri")?.jsonPrimitive?.contentOrNull
        val region = physical["region"]?.jsonObject
        return Loc(
            file = uri,
            line = region?.get("startLine")?.jsonPrimitive?.intOrNull,
            column = region?.get("startColumn")?.jsonPrimitive?.intOrNull,
        )
    }

    private fun ruleLevels(run: JsonObject): Map<String, String> {
        val rules = run["tool"]?.jsonObject?.get("driver")?.jsonObject?.get("rules") as? JsonArray ?: return emptyMap()
        return rules.mapNotNull { ruleElem ->
            val rule = ruleElem.jsonObject
            val id = rule["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val level = rule["defaultConfiguration"]?.jsonObject?.get("level")?.jsonPrimitive?.contentOrNull
            if (level != null) id to level else null
        }.toMap()
    }

    private fun resolveLevel(result: JsonObject, ruleId: String?, rules: Map<String, String>): String {
        val kind = result["kind"]?.jsonPrimitive?.contentOrNull
        if (kind != null && kind != "fail") return "none"
        val direct = result["level"]?.jsonPrimitive?.contentOrNull
        if (!direct.isNullOrBlank()) return direct
        val fromRule = ruleId?.let { rules[it] }
        if (!fromRule.isNullOrBlank()) return fromRule
        return "warning"
    }

    private fun findReports(
        projectDir: File,
        suffix: String,
        notBeforeEpochMs: Long?,
        predicate: (String) -> Boolean,
    ): List<File> {
        if (!projectDir.isDirectory) return emptyList()
        return projectDir.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".gradle" }
            .filter { file ->
                file.isFile &&
                    file.name.endsWith(suffix) &&
                    predicate(file.name) &&
                    file.path.contains("${File.separator}build${File.separator}") &&
                    (notBeforeEpochMs == null || file.lastModified() >= notBeforeEpochMs)
            }
            .toList()
    }

    private fun inferLintTask(file: File, projectDir: File): String? {
        val name = file.name
        val variant = Regex("""lint-results-?(.+)\.(xml|sarif)""").find(name)?.groupValues?.get(1)
        val moduleDir = generateSequence(file.parentFile) { it.parentFile }
            .firstOrNull { File(it, "build").isDirectory && it != file }
        val module = moduleDir?.let { Paths.gradleModulePath(projectDir, it) }
        return when {
            module != null && !variant.isNullOrBlank() -> "$module:lint${variant.replaceFirstChar { it.uppercase() }}"
            module != null -> "$module:lint"
            else -> null
        }
    }

    private fun key(failure: Failure): String =
        listOf(failure.ruleId, failure.file, failure.line, failure.column, failure.message).joinToString("|")
}
