package dev.abr

import java.io.File

object SummaryPrinter {
    fun print(report: AgentReport, out: Appendable = System.out, outFile: File? = null) {
        val seconds = report.durationMs / 1000.0
        if (report.status == "success") {
            out.appendLine("abr: success in ${"%.1f".format(seconds)}s")
        } else {
            val noun = if (report.summary.failureCount == 1) "issue" else "issues"
            out.appendLine("abr: failure (${report.summary.failureCount} $noun) in ${"%.1f".format(seconds)}s")
        }
        if (report.source == "log") {
            out.appendLine("  source log  task durations unavailable")
        }
        out.appendLine(
            "  tasks ${report.taskCounts.total}  failed ${report.taskCounts.failed}  ${report.durationMs}ms",
        )
        for (task in report.tasks.filter { it.status == "failed" }) {
            val duration = task.durationMs?.let { "${it}ms" } ?: "duration unknown"
            out.appendLine("  task ${task.path}  ${task.status}  $duration")
        }
        if (report.summary.truncated > 0) {
            out.appendLine("  truncated ${report.summary.truncated}")
        }
        for (failure in report.failures) {
            val where = buildString {
                failure.file?.let { append(it) }
                failure.line?.let { append(":$it") }
                failure.column?.let { append(":$it") }
                failure.count?.let { append("  x$it") }
            }
            val test = listOfNotNull(failure.className, failure.method).joinToString(".")
            val loc = listOf(where, test).filter { it.isNotBlank() }.joinToString("  ")
            val header = buildString {
                append("  ${failure.kind}")
                failure.task?.let { append("  $it") }
                if (loc.isNotBlank()) append("  $loc")
            }
            out.appendLine(header)
            out.appendLine("    ${failure.message}")
            failure.hint?.let { out.appendLine("    hint: $it") }
        }
        val reportPath = outFile?.absolutePath ?: "${report.projectDir}/build/agent-report.json"
        out.appendLine("report: $reportPath")
    }
}
