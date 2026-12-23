package dev.abr

object LogTasks {
    private val taskLine = Regex("""^> Task (\S+)(?:\s+(\S+))?\s*$""")

    fun parse(log: String): List<TaskTiming> {
        val tasks = LinkedHashMap<String, TaskTiming>()
        for (raw in log.lineSequence()) {
            val match = taskLine.matchEntire(raw.trim()) ?: continue
            val path = match.groupValues[1]
            val marker = match.groupValues[2]
            val status = when (marker) {
                "FAILED" -> "failed"
                "SKIPPED", "NO-SOURCE" -> "skipped"
                else -> "success"
            }
            val previous = tasks[path]
            if (previous == null || status == "failed") {
                tasks[path] = TaskTiming(path = path, status = status, durationMs = null)
            }
        }
        return tasks.values.sortedBy { it.path }
    }

    fun failedPaths(tasks: List<TaskTiming>): List<String> =
        tasks.filter { it.status == "failed" }.map { it.path }

    fun inferExitCode(log: String, failureCount: Int): Int {
        val successful = log.contains("BUILD SUCCESSFUL")
        val failed = log.contains("BUILD FAILED") || log.contains("FAILURE:")
        return when {
            failed -> 1
            successful && failureCount == 0 -> 0
            failureCount > 0 -> 1
            successful -> 0
            else -> 0
        }
    }
}
