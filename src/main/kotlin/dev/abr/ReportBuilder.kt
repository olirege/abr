package dev.abr

import dev.abr.parsers.AnnotationProcessorParser
import dev.abr.parsers.CompileParser
import dev.abr.parsers.DexShrinkerParser
import dev.abr.parsers.GradleFailureParser
import dev.abr.parsers.JunitLogParser
import dev.abr.parsers.JunitXmlParser
import dev.abr.parsers.LintParser
import dev.abr.parsers.ProblemsReportParser
import java.io.File
import java.time.Instant

object ReportBuilder {
    fun build(
        projectDir: File,
        log: String,
        gradle: GradleRun,
        tasks: List<RawTaskTiming>,
        startedAt: Instant,
        durationMs: Long,
        logFile: String?,
        includeWarnings: Boolean,
        source: String = "gradle",
        logTasks: List<TaskTiming>? = null,
    ): AgentReport {
        val options = ParseOptions(projectDir, includeWarnings)
        val candidates = AnsiNormalizer.parseCandidates(log)
        val notBefore = if (source == "gradle") startedAt.toEpochMilli() - 5_000 else null
        val parsed = candidates.map { candidate -> parseFailures(candidate, options, gradle.requestedTasks, notBefore) }
        var failures = parsed.maxBy { scored(it) }
        val gradleFailures = candidates.flatMap { candidate ->
            GradleFailureParser.parse(candidate, options, failures)
        }
        failures = dedupe(failures + gradleFailures)

        if (failures.isEmpty() && gradle.exitCode != 0) {
            failures = listOf(GradleFailureParser.genericFailure(candidates.first(), options))
        }

        // Drop generic task-failed noise when a more specific failure already names the same task.
        val specificTasks = failures.filter { it.kind != "gradle" }.mapNotNull { it.task }.toSet()
        failures = failures.filterNot { failure ->
            failure.kind == "gradle" && failure.task != null && failure.task in specificTasks
        }
        val problemLog = candidates.firstOrNull { mentionsProblems(it) }
        val problems = if (problemLog != null) {
            val notBefore = if (source == "gradle") startedAt.toEpochMilli() - 5_000 else null
            ProblemsReportParser.merge(failures, ProblemsReportParser.parseProject(options, notBefore))
                .filter { problem -> failures.none { existing -> sameMessage(existing.message, problem.message) } }
        } else {
            emptyList()
        }
        failures = failures + problems
        failures = collapseManifest(failures).map { failure ->
            failure.copy(
                message = Paths.relativizeInText(failure.message, projectDir),
                rawExcerpt = failure.rawExcerpt?.let { Paths.relativizeInText(it, projectDir) },
            )
        }

        val kinds = failures.groupingBy { it.kind }.eachCount().toSortedMap()
        val status = if (gradle.exitCode == 0 && failures.none { it.severity == "error" }) "success" else "failure"
        val reportTasks = if (logTasks != null) {
            logTasks.sortedBy { it.path }
        } else {
            fullTasks(tasks, gradle.requestedTasks, durationMs)
        }
        return AgentReport(
            status = status,
            projectDir = projectDir.absolutePath,
            startedAt = startedAt.toString(),
            durationMs = durationMs,
            source = source,
            gradle = gradle,
            taskCounts = ReportCompact.taskCounts(reportTasks),
            tasks = reportTasks,
            summary = ReportSummary(
                failureCount = failures.size,
                kinds = kinds,
                skippedTasks = skippedLaterTasks(reportTasks, log),
            ),
            failures = failures,
            logFile = logFile,
        )
    }

    private fun parseFailures(
        log: String,
        options: ParseOptions,
        requestedTasks: List<String>,
        notBeforeEpochMs: Long?,
    ): List<Failure> {
        val processors = AnnotationProcessorParser.parse(log, options)
        val dex = DexShrinkerParser.parse(log, options)
        val compile = CompileParser.parse(log, options)
        val tests = when {
            !mentionsTests(log, requestedTasks) -> emptyList()
            JunitXmlParser.hasResults(options.projectDir, notBeforeEpochMs) ->
                JunitXmlParser.parseProject(options, notBeforeEpochMs)
            else -> JunitLogParser.parse(log, options)
        }
        val lint = if (mentionsLint(log, requestedTasks)) {
            LintParser.parseProject(options, log, notBeforeEpochMs)
        } else {
            emptyList()
        }
        return processors + dex + compile + tests + lint
    }

    private fun mentionsTests(log: String, requestedTasks: List<String>): Boolean {
        if (requestedTasks.any { isTestTask(it) }) return true
        if (log.contains("There were failing tests")) return true
        return log.lineSequence().mapNotNull { CompileParser.taskPath(it) }.any { isTestTask(it) }
    }

    private fun mentionsLint(log: String, requestedTasks: List<String>): Boolean {
        if (requestedTasks.any { isLintTask(it) }) return true
        if (log.contains("Lint found", ignoreCase = true)) return true
        return log.lineSequence().mapNotNull { CompileParser.taskPath(it) }.any { isLintTask(it) }
    }

    private fun mentionsProblems(log: String): Boolean =
        log.contains("Problems report", ignoreCase = true)

    private fun isTestTask(path: String): Boolean {
        val leaf = path.substringAfterLast(':')
        return leaf == "test" || leaf.startsWith("test") || leaf.startsWith("connected")
    }

    private fun isLintTask(path: String): Boolean =
        path.substringAfterLast(':').contains("lint", ignoreCase = true)

    private fun sameMessage(left: String, right: String): Boolean =
        left.lowercase().replace(Regex("""\s+"""), " ").trim() ==
            right.lowercase().replace(Regex("""\s+"""), " ").trim()

    private fun scored(failures: List<Failure>): Int =
        failures.size * 10 + failures.sumOf { failure ->
            var value = 0
            if (!failure.file.isNullOrBlank()) value += 4
            if (failure.line != null) value += 2
            value
        }

    fun dedupe(failures: List<Failure>): List<Failure> {
        val seen = LinkedHashMap<String, Failure>()
        for (failure in failures) {
            // javac prints the same error twice, and the caret column changes with indentation.
            val columnKey = if (failure.kind == "compile") "" else failure.column?.toString().orEmpty()
            val key = listOf(
                failure.kind,
                failure.file.orEmpty(),
                failure.line?.toString().orEmpty(),
                columnKey,
                failure.className.orEmpty(),
                failure.method.orEmpty(),
                failure.ruleId.orEmpty(),
                normalizeMessage(failure.message),
            ).joinToString("|")
            val previous = seen[key]
            if (previous == null || score(failure) > score(previous)) {
                seen[key] = failure
            }
        }
        return seen.values.toList()
    }

    private fun collapseManifest(failures: List<Failure>): List<Failure> {
        val manifests = failures.filter { it.kind == "manifest" }
        if (manifests.size <= 1) return failures
        val best = manifests.maxBy { score(it) }
        return failures.filter { it.kind != "manifest" } + best
    }

    private fun normalizeMessage(message: String): String =
        message.lowercase()
            .replace(Regex("""\s+"""), " ")
            .replace("manifest merger failed :", "")
            .replace("manifest merger failed:", "")
            .trim()

    private fun score(failure: Failure): Int {
        var value = 0
        if (!failure.file.isNullOrBlank()) value += 4
        if (failure.line != null) value += 2
        if (failure.task?.contains("Manifest") == true) value += 2
        if (failure.message.contains("cannot be smaller")) value += 1
        return value
    }

    private fun skippedLaterTasks(tasks: List<TaskTiming>, log: String): List<String> {
        val fromTasks = tasks.filter { it.status == "skipped" }.map { it.path }
        val fromLog = log.lineSequence().mapNotNull { line ->
            val match = Regex("""^> Task (\S+)\s+SKIPPED\s*$""").matchEntire(line.trim())
            match?.groupValues?.get(1)
        }
        // Timings mark NO-SOURCE as skipped. Keep tasks Gradle printed as SKIPPED.
        return (fromTasks + fromLog)
            .filter { path -> log.contains("> Task $path SKIPPED") }
            .distinct()
            .sorted()
            .ifEmpty { fromLog.toList().distinct().sorted() }
    }

    private fun fullTasks(tasks: List<RawTaskTiming>, requested: List<String>, overallMs: Long): List<TaskTiming> {
        val reported = tasks.map { raw ->
            TaskTiming(path = raw.path, status = raw.status, durationMs = raw.durationMs)
        }.sortedBy { it.path }
        if (reported.isNotEmpty()) return reported
        val requestedNorm = requested.map { if (it.startsWith(":")) it else ":$it" }
        return requestedNorm.map { path ->
            TaskTiming(path = path, status = "skipped", durationMs = overallMs)
        }
    }
}
