package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths

object AnnotationProcessorParser {
    // e: [ksp] /path/File.kt:12: message
    // e: [ksp] /path/File.kt:12:5: message
    // e: [ksp] /path/File.kt 12 message   (KSP1 logger form)
    private val kspLocated = Regex(
        """^[ew]:\s+\[ksp]\s+(?:file://)?(.+?\.(?:kt|kts|java))(?::|\s+)(\d+)(?::(\d+))?:?\s+(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val kspBare = Regex(
        """^[ew]:\s+\[ksp]\s+(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val kaptError = Regex(
        """^error:\s+(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val javac = Regex(
        """^(?:file://)?(.+?\.(?:java|kt)):(\d+):\s+(error|warning):\s+(.*)$""",
    )
    private val kaptTaskFailed = Regex(
        """Execution failed for task '([^']*kapt[^']*)'""",
        RegexOption.IGNORE_CASE,
    )
    private val kspTaskFailed = Regex(
        """Execution failed for task '([^']*ksp[^']*)'""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(log: String, options: ParseOptions): List<Failure> {
        val lines = log.lineSequence().toList()
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            CompileParser.taskPath(raw)?.let { currentTask = it }

            val located = kspLocated.matchEntire(line)
            if (located != null) {
                val message = located.groupValues[4].trim()
                failures += Failure(
                    kind = "ksp",
                    task = currentTask,
                    file = Paths.normalizeFile(located.groupValues[1], options.projectDir),
                    line = located.groupValues[2].toIntOrNull(),
                    column = located.groupValues[3].toIntOrNull(),
                    message = message,
                    hint = Hints.forKsp(message),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                )
                i++
                continue
            }

            val bare = kspBare.matchEntire(line)
            if (bare != null) {
                val message = bare.groupValues[1].trim()
                failures += Failure(
                    kind = "ksp",
                    task = currentTask ?: kspTaskFailed.find(log)?.groupValues?.get(1),
                    message = message,
                    hint = Hints.forKsp(message),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                )
                i++
                continue
            }

            val inKapt = currentTask?.contains("kapt", ignoreCase = true) == true
            if (inKapt) {
                val java = javac.matchEntire(line)
                if (java != null && (java.groupValues[3] == "error" || options.includeWarnings)) {
                    val message = java.groupValues[4].trim()
                    failures += Failure(
                        kind = "kapt",
                        severity = java.groupValues[3],
                        task = currentTask,
                        file = Paths.normalizeFile(java.groupValues[1], options.projectDir),
                        line = java.groupValues[2].toIntOrNull(),
                        message = message,
                        hint = Hints.forKapt(message),
                        rawExcerpt = Paths.excerpt(listOf(line, lines.getOrNull(i + 1).orEmpty())),
                    )
                    i++
                    continue
                }
                val err = kaptError.matchEntire(line)
                if (err != null && !line.startsWith("error: warnings found", ignoreCase = true)) {
                    val message = err.groupValues[1].trim()
                    if (message.isNotBlank() && !message.startsWith("Execution failed")) {
                        failures += Failure(
                            kind = "kapt",
                            task = currentTask ?: kaptTaskFailed.find(log)?.groupValues?.get(1),
                            message = message,
                            hint = Hints.forKapt(message),
                            rawExcerpt = Paths.excerpt(collectAround(lines, i)),
                        )
                    }
                }
            }
            i++
        }

        if (failures.none { it.kind == "kapt" }) {
            kaptTaskFailed.find(log)?.let { match ->
                val message = wrapperMessage(lines, match.groupValues[1])
                failures += Failure(
                    kind = "kapt",
                    task = match.groupValues[1],
                    message = message,
                    hint = Hints.forKapt(message),
                    rawExcerpt = Paths.excerpt(listOf(match.value, message)),
                )
            }
        }
        if (failures.none { it.kind == "ksp" }) {
            kspTaskFailed.find(log)?.let { match ->
                val message = wrapperMessage(lines, match.groupValues[1])
                failures += Failure(
                    kind = "ksp",
                    task = match.groupValues[1],
                    message = message,
                    hint = Hints.forKsp(message),
                    rawExcerpt = Paths.excerpt(listOf(match.value, message)),
                )
            }
        }
        return failures
    }

    private fun wrapperMessage(lines: List<String>, task: String): String {
        val idx = lines.indexOfFirst { it.contains("Execution failed for task '$task'") }
        if (idx >= 0) {
            val next = lines.drop(idx + 1).map { it.trim().removePrefix("> ").trim() }
                .firstOrNull { it.isNotBlank() && !it.startsWith("*") }
            if (!next.isNullOrBlank()) return next
        }
        return "Annotation processing failed for task $task"
    }

    private fun collectAround(lines: List<String>, index: Int): List<String> =
        lines.drop(index).take(4)
}
