package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths

object JunitLogParser {
    private val failedTest = Regex("""^(\S+)\s+>\s+(\S+?)(?:\(\))?\s+FAILED\s*$""")
    private val detailLine = Regex(
        """^\s+(.+?)(?:\s+at\s+(\S+):(\d+))?\s*$""",
    )
    private val frame = Regex("""^\s*at\s+[\w.$]+\.[\w$<>]+\(([^:)]+)(?::(\d+))?\)""")

    fun parse(log: String, options: ParseOptions): List<Failure> {
        val lines = log.lineSequence().toList()
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            CompileParser.taskPath(raw)?.let { currentTask = it }
            val match = failedTest.matchEntire(raw.trim())
            if (match != null) {
                val className = match.groupValues[1]
                val method = match.groupValues[2]
                val detail = lines.getOrNull(i + 1).orEmpty()
                val detailMatch = detailLine.matchEntire(detail)
                val frameMatch = frame.find(detail)
                val fileName = detailMatch?.groupValues?.get(2)?.ifBlank { null }
                    ?: frameMatch?.groupValues?.get(1)
                val lineNo = detailMatch?.groupValues?.get(3)?.toIntOrNull()
                    ?: frameMatch?.groupValues?.get(2)?.toIntOrNull()
                val message = detailMatch?.groupValues?.get(1)?.trim().orEmpty()
                    .ifBlank { "$className.$method failed" }
                val resolved = fileName?.let { Paths.findSourceFile(options.projectDir, it.substringAfterLast('/'), preferTest = true) }
                    ?: fileName
                failures += Failure(
                    kind = "test",
                    task = currentTask,
                    file = resolved,
                    line = lineNo,
                    message = message,
                    hint = Hints.forTest(message) + " JUnit XML was not available, so this failure was parsed from the Gradle log.",
                    rawExcerpt = Paths.excerpt(listOf(raw.trim(), detail.trim())),
                    className = className,
                    method = method,
                )
            }
            i++
        }
        return failures
    }
}
