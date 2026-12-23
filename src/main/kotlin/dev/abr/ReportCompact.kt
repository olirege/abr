package dev.abr

object ReportCompact {
    fun taskCounts(tasks: List<TaskTiming>): TaskCounts {
        var failed = 0
        var executed = 0
        var upToDate = 0
        var skipped = 0
        for (task in tasks) {
            when (task.status) {
                "failed" -> failed++
                "up-to-date" -> upToDate++
                "skipped" -> skipped++
                else -> executed++
            }
        }
        return TaskCounts(
            total = tasks.size,
            failed = failed,
            executed = executed,
            upToDate = upToDate,
            skipped = skipped,
        )
    }

    fun compact(report: AgentReport, limits: ReportLimits): AgentReport {
        val collapsed = collapse(report.failures, limits)
        val truncated = if (limits.maxFailures > 0 && collapsed.size > limits.maxFailures) {
            collapsed.size - limits.maxFailures
        } else {
            0
        }
        val kept = if (truncated > 0) collapsed.take(limits.maxFailures) else collapsed
        val tasks = if (limits.includeTimings) {
            report.tasks
        } else {
            report.tasks.filter { it.status == "failed" }
        }
        val kinds = collapsed.groupingBy { it.kind }.eachCount().toSortedMap()
        return report.copy(
            gradle = report.gradle.copy(command = relativizeCommand(report.gradle.command, report.projectDir)),
            tasks = tasks,
            summary = report.summary.copy(
                failureCount = collapsed.size,
                kinds = kinds,
                truncated = truncated,
            ),
            failures = kept.map { trimFailure(it, limits) },
        )
    }

    fun collapse(failures: List<Failure>, limits: ReportLimits): List<Failure> {
        val groups = LinkedHashMap<String, MutableList<Failure>>()
        for (failure in failures) {
            val key = if (failure.kind == "test" && (!failure.className.isNullOrBlank() || !failure.method.isNullOrBlank())) {
                listOf(
                    failure.kind,
                    failure.className.orEmpty(),
                    failure.method.orEmpty(),
                ).joinToString("|")
            } else {
                listOf(
                    failure.kind,
                    failure.ruleId.orEmpty(),
                    failure.message.lowercase().replace(Regex("""\s+"""), " ").trim(),
                ).joinToString("|")
            }
            groups.getOrPut(key) { mutableListOf() }.add(failure)
        }
        return groups.values.map { group ->
            if (group.size == 1) return@map group.single()
            val ordered = group.sortedWith(
                compareBy<Failure> { it.file.orEmpty() }
                    .thenBy { it.line ?: 0 }
                    .thenBy { it.column ?: 0 }
                    .thenBy { it.task.orEmpty() },
            )
            val first = ordered.first()
            val locations = ordered.mapNotNull { failure ->
                val file = failure.file?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                FailureLocation(file = file, line = failure.line, column = failure.column)
            }.distinct()
            val capped = locations.take(limits.maxLocations)
            val omitted = (locations.size - capped.size).coerceAtLeast(0)
            first.copy(
                count = group.size,
                locations = capped.takeIf { it.isNotEmpty() },
                locationsTruncated = omitted.takeIf { it > 0 },
            )
        }
    }

    fun trimFailure(failure: Failure, limits: ReportLimits): Failure =
        failure.copy(
            task = failure.task?.takeIf { it.isNotBlank() },
            file = failure.file?.takeIf { it.isNotBlank() },
            hint = failure.hint?.takeIf { it.isNotBlank() },
            rawExcerpt = capExcerpt(failure.rawExcerpt, limits.excerptLines, limits.excerptBytes),
            className = failure.className?.takeIf { it.isNotBlank() },
            method = failure.method?.takeIf { it.isNotBlank() },
            ruleId = failure.ruleId?.takeIf { it.isNotBlank() },
        )

    fun capExcerpt(text: String?, maxLines: Int, maxBytes: Int): String? {
        if (text.isNullOrBlank()) return null
        val lines = text.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.take(maxLines.coerceAtLeast(1)).toList()
        if (lines.isEmpty()) return null
        var excerpt = lines.joinToString("\n")
        if (excerpt.toByteArray(Charsets.UTF_8).size <= maxBytes) return excerpt
        val budget = (maxBytes - 3).coerceAtLeast(0)
        val bytes = excerpt.toByteArray(Charsets.UTF_8)
        var end = budget.coerceAtMost(bytes.size)
        while (end > 0 && bytes[end - 1].toInt() and 0xC0 == 0x80) end--
        excerpt = String(bytes, 0, end, Charsets.UTF_8).trimEnd()
        return excerpt + "..."
    }

    private fun relativizeCommand(command: List<String>, projectDir: String): List<String> {
        val root = projectDir.replace('\\', '/').trimEnd('/')
        return command.map { arg ->
            val normalized = arg.replace('\\', '/')
            when {
                normalized == root -> "."
                normalized.startsWith("$root/") -> normalized.removePrefix("$root/")
                normalized.startsWith("-Dabr.timingsFile=$root/") ->
                    "-Dabr.timingsFile=" + normalized.removePrefix("-Dabr.timingsFile=$root/")
                else -> arg
            }
        }
    }
}
