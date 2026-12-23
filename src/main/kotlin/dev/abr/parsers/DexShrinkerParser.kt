package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths

object DexShrinkerParser {
    private val missingClass = Regex(
        """^(?:ERROR:\s*)?(?:R8:\s*)?Missing class\s+(\S+)\s+\(referenced from:\s*(.+)\)\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val duplicateClass = Regex(
        """^(?:ERROR:\s*)?Duplicate class\s+(\S+)\s+found in modules\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val definedMultiple = Regex(
        """^(?:ERROR:\s*)?(?:.*?:\s*)?(?:D8:\s*)?Type\s+(\S+)\s+is defined multiple times:\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val r8Failed = Regex(
        """Compilation failed to complete""",
        RegexOption.IGNORE_CASE,
    )
    private val missingSummary = Regex(
        """Missing classes detected while running R8""",
        RegexOption.IGNORE_CASE,
    )
    private val minifyTaskFailed = Regex(
        """Execution failed for task '([^']*minify[^']*)'""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(log: String, options: ParseOptions): List<Failure> {
        val lines = log.lineSequence().toList()
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        val minifyContext = minifyTaskFailed.containsMatchIn(log) ||
            log.contains("WithR8") ||
            missingSummary.containsMatchIn(log)

        for (raw in lines) {
            val line = raw.trim()
            CompileParser.taskPath(raw)?.let { currentTask = it }
            val kindForTask = kindFor(currentTask, minifyContext)

            val missing = missingClass.matchEntire(line)
            if (missing != null) {
                val className = missing.groupValues[1]
                val referenced = missing.groupValues[2].trim()
                val message = "Missing class $className (referenced from: $referenced)"
                failures += Failure(
                    kind = kindForTask,
                    task = currentTask,
                    message = message,
                    hint = Hints.forMissingClass(className),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                    className = className,
                )
                continue
            }

            val duplicate = duplicateClass.matchEntire(line)
            if (duplicate != null) {
                val className = duplicate.groupValues[1]
                val modules = duplicate.groupValues[2].trim()
                val message = "Duplicate class $className found in modules $modules"
                failures += Failure(
                    kind = if (isMinifyTask(currentTask)) "r8" else "dex",
                    task = currentTask,
                    message = message,
                    hint = Hints.forDuplicateClass(className),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                    className = className,
                )
                continue
            }

            val multiple = definedMultiple.matchEntire(line)
            if (multiple != null) {
                val className = multiple.groupValues[1]
                val locations = multiple.groupValues[2].trim()
                val message = "Type $className is defined multiple times: $locations"
                failures += Failure(
                    kind = "dex",
                    task = currentTask ?: taskFromLog(log, "Dex"),
                    message = message,
                    hint = Hints.forDuplicateClass(className),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                    className = className,
                )
            }
        }

        val unique = dedupeDex(failures)
        val hasSpecific = unique.any { it.kind == "dex" || it.kind == "r8" }
        if (!hasSpecific && missingSummary.containsMatchIn(log)) {
            unique += Failure(
                kind = "r8",
                task = currentTaskFrom(log, "minify") ?: minifyTaskFailed.find(log)?.groupValues?.get(1),
                message = "Missing classes detected while running R8",
                hint = Hints.forMissingClass(null),
                rawExcerpt = Paths.excerpt(lines.filter { missingSummary.containsMatchIn(it) || it.contains("missing_rules") }.take(4)),
            )
        }
        val minifyFailed = minifyTaskFailed.containsMatchIn(log)
        if (unique.none { it.kind == "r8" } && r8Failed.containsMatchIn(log) && minifyFailed) {
            unique += Failure(
                kind = "r8",
                task = minifyTaskFailed.find(log)?.groupValues?.get(1) ?: currentTaskFrom(log, "minify"),
                message = "Compilation failed to complete",
                hint = Hints.forR8("Compilation failed to complete"),
                rawExcerpt = Paths.excerpt(lines.filter { r8Failed.containsMatchIn(it) || it.contains("minify") }.take(4)),
            )
        }
        return unique
    }

    private fun kindFor(task: String?, minifyContext: Boolean): String {
        if (isMinifyTask(task)) return "r8"
        if (minifyContext && task == null) return "r8"
        return "dex"
    }

    private fun isMinifyTask(task: String?): Boolean =
        task?.contains("minify", ignoreCase = true) == true

    private fun currentTaskFrom(log: String, needle: String): String? {
        val match = Regex("""> Task (:\S*$needle\S*)""", RegexOption.IGNORE_CASE).find(log)
        return match?.groupValues?.get(1)
    }

    private fun taskFromLog(log: String, needle: String): String? =
        Regex("""> Task (:\S*$needle\S*) FAILED""").find(log)?.groupValues?.get(1)
            ?: Regex("""Execution failed for task '([^']*$needle[^']*)'""").find(log)?.groupValues?.get(1)

    private fun dedupeDex(failures: List<Failure>): MutableList<Failure> {
        val seen = LinkedHashSet<String>()
        val unique = mutableListOf<Failure>()
        for (failure in failures) {
            val key = listOf(failure.kind, failure.className.orEmpty(), failure.message.substringBefore(":")).joinToString("|")
            if (seen.add(key)) unique += failure
        }
        return unique
    }
}
