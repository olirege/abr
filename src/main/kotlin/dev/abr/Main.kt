package dev.abr

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream
import java.time.Instant
import kotlin.system.exitProcess

private val json = Json {
    prettyPrint = false
    encodeDefaults = true
    explicitNulls = false
}

private val timingsJson = Json {
    prettyPrint = true
    encodeDefaults = true
    explicitNulls = false
}

fun main(args: Array<String>) {
    exitProcess(AbrCli.run(args))
}

object AbrCli {
    fun run(
        args: Array<String>,
        stdout: Appendable = System.out,
        stderr: Appendable = System.err,
        stdin: InputStream = System.`in`,
        timeoutMs: Long? = null,
    ): Int {
        if (args.isEmpty() || args[0] == "-h" || args[0] == "--help" || args[0] == "help") {
            stdout.appendLine(usage())
            return if (args.isEmpty()) 2 else 0
        }
        if (args[0] == "--version" || args[0] == "version") {
            stdout.appendLine("$TOOL_NAME $TOOL_VERSION")
            return 0
        }
        return try {
            when (args[0]) {
                "mcp" -> McpServer.run(args, stdin, stdout, stderr)
                "summary" -> {
                    val parsed = parseSummaryArgs(args) ?: run {
                        stderr.appendLine("abr: invalid arguments")
                        stderr.appendLine(usage())
                        return 2
                    }
                    executeSummary(parsed, stdout)
                }
                "parse" -> {
                    val parsed = parseLogArgs(args) ?: run {
                        stderr.appendLine("abr: invalid arguments")
                        stderr.appendLine(usage())
                        return 2
                    }
                    executeParse(parsed, stdout, stdin)
                }
                else -> {
                    val parsed = parseRunArgs(args) ?: run {
                        stderr.appendLine("abr: invalid arguments")
                        stderr.appendLine(usage())
                        return 2
                    }
                    executeRun(parsed, stdout, timeoutMs)
                }
            }
        } catch (ex: Exception) {
            stderr.appendLine("abr: ${ex.message}")
            3
        }
    }

    private data class RunOptions(
        val projectDir: File,
        val outFile: File?,
        val includeWarnings: Boolean,
        val verbose: Boolean,
        val format: String,
        val tasks: List<String>,
        val extraGradleArgs: List<String>,
        val limits: ReportLimits,
    )

    private data class ParseLogOptions(
        val logPath: String,
        val projectDir: File,
        val outFile: File?,
        val includeWarnings: Boolean,
        val format: String,
        val limits: ReportLimits,
    )

    private data class SummaryOptions(
        val reportFile: File,
        val pathPrefix: String,
        val outFile: File?,
    )

    private fun parseSummaryArgs(args: Array<String>): SummaryOptions? {
        var report: File? = null
        var pathPrefix = ""
        var out: File? = null
        var i = 1
        while (i < args.size) {
            when (val arg = args[i]) {
                "--report" -> {
                    val value = args.getOrNull(++i) ?: return null
                    report = File(value)
                }
                "--path-prefix" -> {
                    pathPrefix = args.getOrNull(++i) ?: return null
                }
                "--out" -> {
                    val value = args.getOrNull(++i) ?: return null
                    out = File(value)
                }
                else -> return null
            }
            i++
        }
        val reportFile = report ?: return null
        return SummaryOptions(reportFile, pathPrefix, out)
    }

    private fun executeSummary(options: SummaryOptions, stdout: Appendable): Int {
        if (!options.reportFile.isFile) {
            error("Report file does not exist: ${options.reportFile.absolutePath}")
        }
        val parser = Json { ignoreUnknownKeys = true }
        val report = parser.decodeFromString(AgentReport.serializer(), options.reportFile.readText())
        val markdown = MarkdownSummary.render(report, options.pathPrefix)
        if (options.outFile != null) {
            options.outFile.parentFile?.mkdirs()
            options.outFile.writeText(markdown)
        } else {
            stdout.append(markdown)
        }
        return 0
    }

    private fun parseRunArgs(args: Array<String>): RunOptions? {
        var i = 0
        if (args[0] == "run") i = 1
        var project = File(".").canonicalFile
        var out: File? = null
        var includeWarnings = false
        var verbose = false
        var format = "json"
        var limits = ReportLimits()
        val extra = mutableListOf<String>()
        val tasks = mutableListOf<String>()
        var afterDash = false
        while (i < args.size) {
            val arg = args[i]
            when {
                afterDash -> {
                    if (arg.startsWith("-")) extra += arg else tasks += arg
                }
                arg == "--" -> afterDash = true
                arg == "--project" -> {
                    val value = args.getOrNull(++i) ?: return null
                    project = File(value).canonicalFile
                }
                arg == "--out" -> {
                    val value = args.getOrNull(++i) ?: return null
                    out = File(value)
                }
                arg == "--format" -> {
                    val value = args.getOrNull(++i) ?: return null
                    if (value !in setOf("json", "sarif", "both")) return null
                    format = value
                }
                arg == "--include-warnings" -> includeWarnings = true
                arg == "--verbose" -> verbose = true
                arg == "--timings" -> limits = limits.copy(includeTimings = true)
                arg == "--max-failures" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 0) return null
                    limits = limits.copy(maxFailures = value)
                }
                arg == "--excerpt-lines" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 1) return null
                    limits = limits.copy(excerptLines = value)
                }
                arg == "--excerpt-bytes" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 1) return null
                    limits = limits.copy(excerptBytes = value)
                }
                arg.startsWith("-") -> extra += arg
                else -> tasks += arg
            }
            i++
        }
        if (tasks.isEmpty()) return null
        return RunOptions(project, out, includeWarnings, verbose, format, tasks, extra, limits)
    }

    private fun parseLogArgs(args: Array<String>): ParseLogOptions? {
        var i = 1
        var logPath: String? = null
        var project = File(".").canonicalFile
        var out: File? = null
        var includeWarnings = false
        var format = "json"
        var limits = ReportLimits()
        while (i < args.size) {
            when (val arg = args[i]) {
                "--from-log" -> {
                    logPath = args.getOrNull(++i) ?: return null
                }
                "--project-dir", "--project" -> {
                    val value = args.getOrNull(++i) ?: return null
                    project = File(value).canonicalFile
                }
                "--out" -> {
                    val value = args.getOrNull(++i) ?: return null
                    out = File(value)
                }
                "--format" -> {
                    val value = args.getOrNull(++i) ?: return null
                    if (value !in setOf("json", "sarif", "both")) return null
                    format = value
                }
                "--include-warnings" -> includeWarnings = true
                "--timings" -> limits = limits.copy(includeTimings = true)
                "--max-failures" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 0) return null
                    limits = limits.copy(maxFailures = value)
                }
                "--excerpt-lines" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 1) return null
                    limits = limits.copy(excerptLines = value)
                }
                "--excerpt-bytes" -> {
                    val value = args.getOrNull(++i)?.toIntOrNull() ?: return null
                    if (value < 1) return null
                    limits = limits.copy(excerptBytes = value)
                }
                else -> return null
            }
            i++
        }
        if (logPath.isNullOrBlank()) return null
        return ParseLogOptions(logPath, project, out, includeWarnings, format, limits)
    }

    private fun executeRun(options: RunOptions, stdout: Appendable, timeoutMs: Long? = null): Int {
        val projectDir = options.projectDir
        if (!projectDir.isDirectory) {
            error("Project directory does not exist: $projectDir")
        }
        val started = Instant.now()
        val startedMs = System.currentTimeMillis()
        val workDir = File(projectDir, "build/abr")
        workDir.mkdirs()
        val initScript = File(workDir, "abr-timings.init.gradle")
        val timingsFile = File(workDir, "task-timings.tsv")
        val logFile = File(workDir, "gradle.log")
        GradleInvoker.extractInitScript(initScript)
        timingsFile.delete()

        val invocation = GradleInvoker.run(
            projectDir = projectDir,
            tasks = options.tasks,
            extraArgs = options.extraGradleArgs,
            initScript = initScript,
            timingsFile = timingsFile,
            logFile = logFile,
            verbose = options.verbose,
            timeoutMs = timeoutMs,
        )
        val durationMs = System.currentTimeMillis() - startedMs
        val report = ReportBuilder.build(
            projectDir = projectDir,
            log = invocation.log,
            gradle = GradleRun(
                command = invocation.command,
                exitCode = invocation.exitCode,
                requestedTasks = options.tasks,
            ),
            tasks = TaskTimings.read(timingsFile),
            startedAt = started,
            durationMs = durationMs,
            logFile = Paths.normalizeFile(logFile.absolutePath, projectDir),
            includeWarnings = options.includeWarnings,
            source = "gradle",
        )
        return writeReport(report, projectDir, options.outFile, options.format, options.limits, stdout)
    }

    private fun executeParse(options: ParseLogOptions, stdout: Appendable, stdin: InputStream): Int {
        val projectDir = options.projectDir
        if (!projectDir.isDirectory) {
            error("Project directory does not exist: $projectDir")
        }
        val started = Instant.now()
        val startedMs = System.currentTimeMillis()
        val log = if (options.logPath == "-") {
            stdin.bufferedReader().readText()
        } else {
            val file = File(options.logPath)
            if (!file.isFile) error("Log file does not exist: ${file.absolutePath}")
            file.readText()
        }
        val normalized = AnsiNormalizer.normalize(log)
        val logTasks = LogTasks.parse(normalized).ifEmpty { LogTasks.parse(AnsiNormalizer.stripAnsi(log)) }
        val preliminaryFailures = 0
        val exitCode = LogTasks.inferExitCode(normalized + "\n" + AnsiNormalizer.stripAnsi(log), preliminaryFailures)
        val durationMs = System.currentTimeMillis() - startedMs
        val logFile = if (options.logPath == "-") null else Paths.normalizeFile(File(options.logPath).absolutePath, projectDir)
        val report = ReportBuilder.build(
            projectDir = projectDir,
            log = log,
            gradle = GradleRun(
                command = listOf("abr", "parse", "--from-log", options.logPath),
                exitCode = exitCode,
                requestedTasks = LogTasks.failedPaths(logTasks),
            ),
            tasks = emptyList(),
            startedAt = started,
            durationMs = durationMs,
            logFile = logFile,
            includeWarnings = options.includeWarnings,
            source = "log",
            logTasks = logTasks,
        )
        // If the log never printed BUILD FAILED/SUCCESSFUL, trust the parsed failures.
        val adjusted = if (exitCode == 0 && report.failures.any { it.severity == "error" }) {
            report.copy(status = "failure", gradle = report.gradle.copy(exitCode = 1))
        } else {
            report
        }
        return writeReport(adjusted, projectDir, options.outFile, options.format, options.limits, stdout)
    }

    private fun writeReport(
        report: AgentReport,
        projectDir: File,
        requestedOut: File?,
        format: String,
        limits: ReportLimits,
        stdout: Appendable,
    ): Int {
        val timingsFile = File(projectDir, "build/abr/timings.json")
        timingsFile.parentFile?.mkdirs()
        timingsFile.writeText(encodeTimings(report) + "\n")
        val timingsPath = Paths.normalizeFile(timingsFile.absolutePath, projectDir)
        val full = report.copy(timingsFile = timingsPath)
        val compact = ReportCompact.compact(full, limits)
        writeDrilldownFailures(projectDir, full, limits)
        val jsonFile = when (format) {
            "sarif" -> null
            else -> requestedOut ?: File(projectDir, "build/agent-report.json")
        }
        val sarifFile = when (format) {
            "json" -> null
            "sarif" -> requestedOut ?: File(projectDir, "build/agent-report.sarif")
            else -> sarifSibling(requestedOut ?: File(projectDir, "build/agent-report.json"))
        }
        jsonFile?.let { file ->
            file.parentFile?.mkdirs()
            file.writeText(encodeReport(compact) + "\n")
        }
        sarifFile?.let { file ->
            file.parentFile?.mkdirs()
            file.writeText(SarifWriter.encode(full) + "\n")
        }
        SummaryPrinter.print(compact, stdout, jsonFile ?: sarifFile)
        if (jsonFile != null && sarifFile != null) {
            stdout.appendLine("sarif: ${sarifFile.absolutePath}")
        }
        return if (report.status == "success") 0 else 1
    }

    private fun writeDrilldownFailures(projectDir: File, full: AgentReport, limits: ReportLimits) {
        val collapsed = ReportCompact.collapse(full.failures, limits)
        val kept = if (limits.maxFailures > 0) collapsed.take(limits.maxFailures) else collapsed
        val drillLimits = limits.copy(
            excerptLines = DRILLDOWN_EXCERPT_MAX_LINES,
            excerptBytes = DRILLDOWN_EXCERPT_MAX_BYTES,
        )
        val failures = kept.map { ReportCompact.trimFailure(it, drillLimits) }
        val file = File(projectDir, "build/abr/failures.json")
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Failure.serializer()), failures) + "\n")
    }

    private fun sarifSibling(jsonFile: File): File {
        val name = jsonFile.name
        val sarifName = if (name.endsWith(".json")) name.removeSuffix(".json") + ".sarif" else "$name.sarif"
        return File(jsonFile.parentFile ?: File("."), sarifName)
    }

    private fun encodeTimings(report: AgentReport): String {
        val encodedTasks = timingsJson.encodeToJsonElement(report.tasks).jsonArray.map { element ->
            val task = element.jsonObject
            if (report.source != "log" || "durationMs" in task) task
            else JsonObject(task + ("durationMs" to JsonNull))
        }
        val payload = buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("source", report.source)
            put("tasks", kotlinx.serialization.json.JsonArray(encodedTasks))
        }
        return timingsJson.encodeToString(payload)
    }

    private fun encodeReport(report: AgentReport): String {
        val encoded = json.encodeToJsonElement(report).jsonObject
        val cleaned = buildJsonObject {
            for ((key, value) in encoded) {
                if (key == "tasks" && report.tasks.isEmpty()) continue
                if (key == "summary") {
                    put(key, dropZeroTruncated(value.jsonObject))
                } else if (key == "failures") {
                    put(key, kotlinx.serialization.json.JsonArray(value.jsonArray.map { dropEmptyFailureFields(it.jsonObject) }))
                } else {
                    put(key, value)
                }
            }
        }
        if (report.source != "log" || report.tasks.isEmpty()) return json.encodeToString(cleaned)
        val tasks = cleaned["tasks"]!!.jsonArray.map { element ->
            val task = element.jsonObject
            if ("durationMs" in task) task else JsonObject(task + ("durationMs" to JsonNull))
        }
        val withNullDurations = buildJsonObject {
            for ((key, value) in cleaned) {
                if (key == "tasks") put("tasks", kotlinx.serialization.json.JsonArray(tasks))
                else put(key, value)
            }
        }
        return json.encodeToString(withNullDurations)
    }

    private fun dropZeroTruncated(summary: JsonObject): JsonObject {
        if (summary["truncated"]?.toString() != "0") return summary
        return JsonObject(summary.filterKeys { it != "truncated" })
    }

    private fun dropEmptyFailureFields(failure: JsonObject): JsonObject {
        val kept = failure.filter { (key, value) ->
            when {
                key == "locations" && value.jsonArray.isEmpty() -> false
                value is kotlinx.serialization.json.JsonPrimitive && value.isString && value.content.isBlank() -> false
                else -> true
            }
        }
        return JsonObject(kept)
    }

    fun usage(): String = """
        abr — agent-readable Android build report

        Usage:
          abr run [--project DIR] [--out FILE] [--format json|sarif|both] [--timings] [--max-failures N] [--excerpt-lines N] [--excerpt-bytes N] [--include-warnings] [--verbose] -- <gradle tasks...>
          abr parse --from-log FILE [--project-dir DIR] [--out FILE] [--format json|sarif|both] [--timings] [--max-failures N] [--excerpt-lines N] [--excerpt-bytes N] [--include-warnings]
          abr parse --from-log - [--project-dir DIR] [--out FILE] [--format json|sarif|both] [--timings] [--max-failures N]
          abr summary --report FILE [--path-prefix DIR] [--out FILE]
          abr mcp [--timeout SECONDS]

        `run` executes the given Gradle tasks, then writes a compact JSON report.
        `parse --from-log` builds the same report from an existing Gradle console log
        and does not rebuild. Use `--from-log -` to read the log from stdin.
        The default JSON is compact. It lists failed tasks only. Full task timings
        are written to build/abr/timings.json. Pass `--timings` to include that list
        in the report. `--max-failures` defaults to 20; use 0 to keep every failure.
        Repeated failures with the same kind, rule, and message are collapsed.
        Test failures collapse by class and method.
        `rawExcerpt` defaults to 10 lines and 1024 bytes.

        Reports default to <project>/build/agent-report.json. Stdout is a short human
        summary. `abr summary` renders a JSON report as Markdown. `abr mcp` serves the
        same reports over MCP stdio. The target project's build files
        are not modified.

        Examples:
          abr run -- :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
          abr run --project /path/to/app -- :app:lintDebug
          abr parse --from-log build/abr/gradle.log --project-dir .
          abr parse --from-log - --project-dir /path/to/app < gradle.log
          abr summary --report build/agent-report.json
          abr mcp --timeout 600
    """.trimIndent()
}
