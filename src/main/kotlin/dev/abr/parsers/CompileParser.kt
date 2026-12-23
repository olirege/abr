package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths

object CompileParser {
    // Kotlin 2.0+: e: file:///path/Foo.kt:10:5 Message
    private val kotlinNew = Regex(
        """^([ew]):\s+(?:file://)?(.+?\.(?:kt|kts)):(\d+):(\d+):?\s+(.*)$""",
    )

    // Kotlin 1.x: e: /path/Foo.kt: (10, 5): Message
    private val kotlinOld = Regex(
        """^([ew]):\s+(?:file://)?(.+?\.(?:kt|kts)):\s+\((\d+),\s*(\d+)\):\s+(.*)$""",
    )

    // javac: /path/Foo.java:10: error: message
    private val javac = Regex(
        """^(?:file://)?(.+?\.java):(\d+):\s+(error|warning):\s+(.*)$""",
    )

    fun parse(log: String, options: ParseOptions): List<Failure> {
        val lines = log.lineSequence().toList()
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            taskPath(line)?.let { currentTask = it }
            if (line.contains("[ksp]")) {
                i++
                continue
            }

            val kotlin = kotlinNew.matchEntire(line.trim()) ?: kotlinOld.matchEntire(line.trim())
            if (kotlin != null) {
                val severity = if (kotlin.groupValues[1] == "w") "warning" else "error"
                if (severity == "error" || options.includeWarnings) {
                    val excerptLines = mutableListOf(line.trim())
                    var j = i + 1
                    while (j < lines.size && j <= i + 3) {
                        val next = lines[j]
                        if (next.startsWith(" ") || next.startsWith("\t") || next.trimStart().startsWith("^")) {
                            excerptLines.add(next)
                            j++
                        } else {
                            break
                        }
                    }
                    val message = kotlin.groupValues[5].trim()
                    failures += Failure(
                        kind = "compile",
                        severity = severity,
                        task = currentTask,
                        file = Paths.normalizeFile(kotlin.groupValues[2], options.projectDir),
                        line = kotlin.groupValues[3].toInt(),
                        column = kotlin.groupValues[4].toInt(),
                        message = message,
                        hint = Hints.forCompile(message),
                        rawExcerpt = Paths.excerpt(excerptLines),
                    )
                }
                i++
                continue
            }

            val java = javac.matchEntire(line.trim())
            if (java != null && currentTask?.contains("kapt", ignoreCase = true) != true) {
                val severity = java.groupValues[3]
                if (severity == "error" || options.includeWarnings) {
                    val excerptLines = mutableListOf(line.trim())
                    var j = i + 1
                    while (j < lines.size && excerptLines.size < 4) {
                        val next = lines[j]
                        if (next.isBlank()) break
                        if (javac.containsMatchIn(next.trim()) || next.startsWith("> Task") || next.startsWith("e: ") || next.startsWith("w: ")) break
                        excerptLines.add(next)
                        j++
                    }
                    val message = java.groupValues[4].trim()
                    failures += relocateDagger(
                        Failure(
                            kind = "compile",
                            severity = severity,
                            task = currentTask,
                            file = Paths.normalizeFile(java.groupValues[1], options.projectDir),
                            line = java.groupValues[2].toInt(),
                            column = caretColumn(lines.getOrNull(i + 2)),
                            message = message,
                            hint = Hints.forCompile(message),
                            rawExcerpt = Paths.excerpt(excerptLines),
                        ),
                        lines,
                        i,
                        options,
                    )
                }
            }
            i++
        }
        return failures
    }

    private val missingBinding = Regex(
        """(?:\[Dagger/MissingBinding]\s+)?([\w.$]+)\s+cannot be provided""",
    )
    private val daggerConsumer = Regex("""(?:]\s*)?([\w.$]+)\(""")

    private fun relocateDagger(
        failure: Failure,
        lines: List<String>,
        index: Int,
        options: ParseOptions,
    ): Failure {
        val message = failure.message
        if (!message.contains("MissingBinding") && !message.contains("cannot be provided")) return failure
        val missing = missingBinding.find(message)?.groupValues?.get(1)
        var consumer: String? = null
        val limit = minOf(lines.size, index + 25)
        var j = index + 1
        while (j < limit) {
            val trimmed = lines[j].trim()
            if (trimmed.endsWith("is injected at") || trimmed.endsWith("is requested at")) {
                val next = lines.getOrNull(j + 1)?.trim().orEmpty()
                val cls = daggerConsumer.find(next)?.groupValues?.get(1)
                if (cls != null && isProjectClass(cls)) {
                    consumer = cls
                    break
                }
            }
            if (trimmed.matches(Regex("""\d+ errors?"""))) break
            j++
        }
        val hint = Hints.forHilt(message)
        val simple = consumer?.substringAfterLast('.')
        val source = simple?.let {
            Paths.findSourceFile(options.projectDir, "$it.kt", preferTest = false)
                ?: Paths.findSourceFile(options.projectDir, "$it.java", preferTest = false)
        } ?: return failure.copy(hint = hint)
        val needle = missing?.substringAfterLast('.').orEmpty()
        val line = Paths.lineContaining(options.projectDir, source, needle)
        return failure.copy(file = source, line = line, column = null, hint = hint)
    }

    private fun isProjectClass(className: String): Boolean {
        if (!className.contains('.')) return false
        if (className.startsWith("dagger.") || className.startsWith("javax.") || className.startsWith("java.")) return false
        if (className.contains("hilt.android") || className.contains("_Hilt") ||
            className.endsWith("_Factory") || className.endsWith("_MembersInjector")
        ) {
            return false
        }
        return true
    }

    private fun caretColumn(line: String?): Int? {
        if (line == null) return null
        val idx = line.indexOf('^')
        return if (idx >= 0) idx + 1 else null
    }

    internal fun taskPath(line: String): String? {
        val trimmed = line.trim()
        val match = Regex("""^> Task (\S+)""").find(trimmed) ?: return null
        return match.groupValues[1]
    }
}
