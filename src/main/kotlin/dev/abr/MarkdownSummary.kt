package dev.abr

object MarkdownSummary {
    fun render(report: AgentReport, pathPrefix: String = ""): String {
        val out = StringBuilder()
        val status = report.status
        out.appendLine("## abr")
        out.appendLine()
        out.appendLine("- **Status:** `$status`")
        out.appendLine("- **Failures:** ${report.summary.failureCount}")
        if (report.summary.truncated > 0) {
            out.appendLine("- **Truncated:** ${report.summary.truncated}")
        }
        out.appendLine("- **Duration:** ${report.durationMs} ms")
        out.appendLine("- **Tasks:** ${report.taskCounts.total} total, ${report.taskCounts.failed} failed")
        report.logFile?.let { out.appendLine("- **Log:** `${escapeCode(it)}`") }
        out.appendLine()

        if (report.failures.isEmpty()) {
            out.appendLine("No failures.")
            return out.toString()
        }

        out.appendLine("### Failures")
        out.appendLine()
        for (failure in report.failures) {
            out.appendLine(failureItem(failure, pathPrefix))
            failure.hint?.takeIf { it.isNotBlank() }?.let { hint ->
                out.appendLine("  - Hint: ${escapeText(hint)}")
            }
            val extra = failure.locations.orEmpty().drop(1)
            if (extra.isNotEmpty()) {
                val links = extra.joinToString(", ") { locationLink(it.file, it.line, pathPrefix) }
                val omitted = failure.locationsTruncated?.let { " ($it more omitted)" }.orEmpty()
                out.appendLine("  - Also: $links$omitted")
            } else if ((failure.locationsTruncated ?: 0) > 0) {
                out.appendLine("  - Also: ${failure.locationsTruncated} more locations omitted")
            }
        }
        return out.toString()
    }

    private fun failureItem(failure: Failure, pathPrefix: String): String {
        val location = locationLink(failure.file, failure.line, pathPrefix)
        val count = failure.count?.let { " ×$it" }.orEmpty()
        val task = failure.task?.let { " `${escapeCode(it)}`" }.orEmpty()
        val where = if (location.isNotBlank()) " $location" else ""
        return "- **${escapeText(failure.kind)}**$task$where$count: ${escapeText(failure.message)}"
    }

    private fun locationLink(file: String?, line: Int?, pathPrefix: String): String {
        val relative = file?.takeIf { it.isNotBlank() } ?: return ""
        val path = joinPrefix(pathPrefix, relative)
        val label = if (line != null) "$path:$line" else path
        val target = if (line != null) "$path#L$line" else path
        return "[`${escapeCode(label)}`](${escapeLink(target)})"
    }

    private fun joinPrefix(prefix: String, file: String): String {
        val cleanFile = file.replace('\\', '/').removePrefix("./")
        if (cleanFile.startsWith("/") || prefix.isBlank() || prefix == ".") return cleanFile
        val cleanPrefix = prefix.replace('\\', '/').trim('/').removePrefix("./")
        if (cleanPrefix.isBlank() || cleanFile.startsWith("$cleanPrefix/")) return cleanFile
        return "$cleanPrefix/$cleanFile"
    }

    private fun escapeText(value: String): String =
        value.replace("\\", "\\\\")
            .replace("`", "\\`")
            .replace("*", "\\*")
            .replace("_", "\\_")
            .replace("[", "\\[")
            .replace("]", "\\]")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    private fun escapeCode(value: String): String = value.replace("`", "'")

    private fun escapeLink(value: String): String =
        value.replace(" ", "%20").replace(")", "%29").replace("(", "%28")
}
