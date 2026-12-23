package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths
import java.io.File

object GradleFailureParser {
    private val manifestLine = Regex(
        """^(?:file://)?(.+AndroidManifest\.xml)(?::(\d+)(?::(\d+)(?:-\d+:\d+)?)?)?\s*(?:Error:)?\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    // AGP prints either `path:line: error:` or `ERROR: path:line:col-endLine:endCol: AAPT: error:`.
    // Keep `error:` lowercase so lint's `Error:` lines are not classified as AAPT failures.
    private val aaptLine = Regex(
        """^(?:ERROR:\s*)?(?:file://)?(.+?\.(?:xml|png|jpg|jpeg|webp|gradle|kts)):(\d+)(?::(\d+)(?:-\d+:\d+)?)?:\s*(?:AAPT:\s*)?error:\s*(.*)$""",
    )
    private val aaptFlat = Regex(
        """^error:\s+(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val buildFileLine = Regex(
        """Build file '([^']+)' line:\s*(\d+)""",
    )
    private val couldNotFind = Regex(
        """Could not (?:find|resolve)\s+(.+)""",
    )

    fun parse(log: String, options: ParseOptions, existing: List<Failure>): List<Failure> {
        val lines = log.lineSequence().toList()
        val failures = mutableListOf<Failure>()
        var currentTask: String? = null
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            CompileParser.taskPath(raw)?.let { currentTask = it }

            val manifestMatch = manifestLine.matchEntire(line)
            if (manifestMatch != null && isManifestMergerLine(line)) {
                val detail = lines.getOrNull(i + 1)?.trim()?.removePrefix("Error:")?.trim().orEmpty()
                    .ifBlank { manifestMatch.groupValues[4] }
                    .ifBlank { line }
                failures += manifestFailure(
                    options = options,
                    task = currentTask ?: taskFromNearby(lines, i),
                    file = Paths.normalizeFile(manifestMatch.groupValues[1], options.projectDir),
                    lineNo = manifestMatch.groupValues[2].toIntOrNull(),
                    column = manifestMatch.groupValues[3].toIntOrNull(),
                    message = detail,
                    excerpt = listOf(line, lines.getOrNull(i + 1).orEmpty(), lines.getOrNull(i + 2).orEmpty()),
                )
            }

            if (line.contains("uses-sdk:minSdkVersion", ignoreCase = true) &&
                line.contains("cannot be smaller", ignoreCase = true)
            ) {
                failures += manifestFailure(
                    options = options,
                    task = currentTask ?: taskFromNearby(lines, i),
                    file = findManifestFile(options),
                    lineNo = null,
                    column = null,
                    message = line.removePrefix("> ").removePrefix("Manifest merger failed :").trim(),
                    excerpt = collectBlock(lines, i, 4),
                )
            }

            if (line.contains("Manifest merger failed", ignoreCase = true) &&
                failures.none { it.kind == "manifest" }
            ) {
                val detail = line.substringAfter("Manifest merger failed").trim().removePrefix(":").trim()
                    .ifBlank { line }
                failures += manifestFailure(
                    options = options,
                    task = currentTask ?: taskFromNearby(lines, i),
                    file = findManifestFile(options),
                    lineNo = null,
                    column = null,
                    message = detail,
                    excerpt = collectBlock(lines, i, 5),
                )
            }

            val xmlParse = xmlParseError(line, lines, i, options, currentTask)
            if (xmlParse != null) {
                failures += xmlParse
            }

            val aapt = aaptLine.matchEntire(line)
            if (aapt != null) {
                val message = aapt.groupValues[4].trim()
                val file = resolveAaptFile(aapt.groupValues[1], options, currentTask)
                val located = refineMissingResource(file, aapt.groupValues[2].toIntOrNull(), aapt.groupValues[3].toIntOrNull(), message, options)
                val nearby = nearbyResourceName(message, options)
                failures += Failure(
                    kind = aaptKind(file),
                    task = currentTask,
                    file = file,
                    line = located.first,
                    column = located.second,
                    message = message,
                    hint = aaptHint(file, message, nearby),
                    rawExcerpt = Paths.excerpt(listOf(line)),
                )
            } else if (line.contains("Android resource linking failed", ignoreCase = true)) {
                val next = lines.drop(i + 1).take(6)
                val nested = next.firstOrNull { aaptLine.containsMatchIn(it.trim()) || aaptFlat.containsMatchIn(it.trim()) }
                if (nested != null && aaptLine.matchEntire(nested.trim()) == null) {
                    val message = aaptFlat.matchEntire(nested.trim())?.groupValues?.get(1) ?: nested.trim()
                    failures += Failure(
                        kind = "aapt",
                        task = currentTask,
                        message = message,
                        hint = Hints.forAapt(message, nearbyResourceName(message, options)),
                        rawExcerpt = Paths.excerpt(listOf(line) + next.take(3)),
                    )
                }
            }

            if (line.contains("Could not resolve", ignoreCase = true) ||
                line.contains("Could not find ", ignoreCase = true) ||
                line.contains("Could not determine the dependencies", ignoreCase = true)
            ) {
                val message = couldNotFind.find(line)?.groupValues?.get(1)?.let { "Could not resolve $it" } ?: line.removePrefix("> ").trim()
                failures += Failure(
                    kind = "dependency",
                    task = currentTask ?: taskFromNearby(lines, i),
                    message = message,
                    hint = Hints.forDependency(message),
                    rawExcerpt = Paths.excerpt(collectBlock(lines, i, 5)),
                )
            }

            val buildFile = buildFileLine.find(line)
            if (buildFile != null) {
                val message = lines.drop(i).take(6).firstOrNull {
                    it.trim().startsWith(">") || it.contains("Could not") || it.contains("error", ignoreCase = true)
                }?.trim()?.removePrefix(">")?.trim() ?: line
                failures += Failure(
                    kind = "configuration",
                    task = currentTask,
                    file = Paths.normalizeFile(buildFile.groupValues[1], options.projectDir),
                    line = buildFile.groupValues[2].toIntOrNull(),
                    message = message,
                    hint = Hints.forConfiguration(message),
                    rawExcerpt = Paths.excerpt(collectBlock(lines, i, 6)),
                )
            }

            i++
        }

        val specific = failures.distinctBy { failure ->
            listOf(failure.kind, failure.file.orEmpty(), failure.line?.toString().orEmpty(), failure.message).joinToString("|")
        }
        val combined = existing + specific
        if (combined.isEmpty() && looksFailed(log)) {
            return listOf(genericFailure(log, options))
        }
        return specific.map { failure ->
            failure.copy(message = Paths.relativizeInText(failure.message, options.projectDir))
        }
    }

    private fun manifestFailure(
        options: ParseOptions,
        task: String?,
        file: String?,
        lineNo: Int?,
        column: Int?,
        message: String,
        excerpt: List<String>,
    ): Failure {
        val cleaned = Paths.relativizeInText(message.removePrefix("> ").trim(), options.projectDir)
        return Failure(
            kind = "manifest",
            task = task,
            file = file ?: findManifestFile(options),
            line = lineNo,
            column = column,
            message = cleaned,
            hint = Hints.forManifest(cleaned),
            rawExcerpt = Paths.excerpt(excerpt.map { Paths.relativizeInText(it, options.projectDir) }),
        )
    }

    fun genericFailure(log: String, options: ParseOptions): Failure {
        val lines = log.lineSequence().toList()
        val start = lines.indexOfFirst { it.contains("FAILURE:") || it.contains("What went wrong:") }
        val block = if (start >= 0) collectBlock(lines, start, 10) else lines.takeLast(8)
        val message = lines.firstOrNull { it.trim().startsWith(">") && it.contains("Execution failed") }
            ?: lines.firstOrNull { it.contains("What went wrong:") }?.let {
                lines.getOrNull(lines.indexOf(it) + 1)
            }
            ?: block.firstOrNull { it.isNotBlank() }
            ?: "Gradle build failed"
        val task = Regex("""Execution failed for task '([^']+)'""").find(log)?.groupValues?.get(1)
        val buildFile = buildFileLine.find(log)
        return Failure(
            kind = "gradle",
            task = task,
            file = buildFile?.groupValues?.get(1)?.let { Paths.normalizeFile(it, options.projectDir) },
            line = buildFile?.groupValues?.get(2)?.toIntOrNull(),
            message = message.trim().removePrefix("> ").trim(),
            hint = Hints.forGradle(message),
            rawExcerpt = Paths.excerpt(block),
        )
    }

    private fun isManifestMergerLine(line: String): Boolean {
        if (line.startsWith("ERROR:") || line.contains("AAPT:")) return false
        if (Regex("""\[[A-Za-z][A-Za-z0-9]+\]\s*$""").containsMatchIn(line)) return false
        return line.contains("Error:")
    }

    private fun looksFailed(log: String): Boolean =
        log.contains("BUILD FAILED") || log.contains("FAILURE:")

    private fun collectBlock(lines: List<String>, start: Int, max: Int): List<String> =
        lines.drop(start).take(max).map { it.trimEnd() }

    private fun taskFromNearby(lines: List<String>, index: Int): String? {
        for (i in index downTo (index - 30).coerceAtLeast(0)) {
            CompileParser.taskPath(lines[i])?.let { return it }
            val exec = Regex("""Execution failed for task '([^']+)'""").find(lines[i])
            if (exec != null) return exec.groupValues[1]
        }
        for (i in index until (index + 20).coerceAtMost(lines.size)) {
            val exec = Regex("""Execution failed for task '([^']+)'""").find(lines[i])
            if (exec != null) return exec.groupValues[1]
        }
        return null
    }

    private fun findManifestLocation(block: List<String>, options: ParseOptions): Triple<String?, Int?, Int?>? {
        for (line in block) {
            val match = manifestLine.matchEntire(line.trim()) ?: continue
            return Triple(
                Paths.normalizeFile(match.groupValues[1], options.projectDir),
                match.groupValues[2].toIntOrNull(),
                match.groupValues[3].toIntOrNull(),
            )
        }
        return findManifestFile(options)?.let { Triple(it, null, null) }
    }

    private val missingResource = Regex("""resource\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.]+)\b""")

    private fun refineMissingResource(
        file: String?,
        line: Int?,
        column: Int?,
        message: String,
        options: ParseOptions,
    ): Pair<Int?, Int?> {
        val match = missingResource.find(message) ?: return line to column
        val relative = file ?: return line to column
        val source = File(options.projectDir, relative)
        if (!source.isFile) return line to column
        val needle = "@${match.groupValues[1]}/${match.groupValues[2]}"
        val lines = source.readLines()
        val diagnostic = line?.let { lines.getOrNull(it - 1) }
        if (diagnostic != null && diagnostic.contains(needle)) return line to column
        val hits = lines.mapIndexedNotNull { index, text ->
            val at = text.indexOf(needle)
            if (at >= 0) (index + 1) to (at + 1) else null
        }
        if (hits.isEmpty()) return line to column
        val chosen = hits.firstOrNull { hit -> line == null || hit.first >= line } ?: hits.first()
        return chosen
    }

    private val agpResourcePath = Regex(
        """(?:^|/)(anim|animator|color|drawable|font|layout|menu|mipmap|navigation|raw|xml|values(?:-[^/]+)?)/([^/:]+)$""",
    )

    private fun resolveAaptFile(raw: String, options: ParseOptions, task: String?): String? {
        val normalized = Paths.normalizeFile(raw, options.projectDir)
        if (normalized != null && File(options.projectDir, normalized).isFile) return normalized
        val bareName = raw.replace('\\', '/').substringAfterLast('/')
        if (bareName.isNotBlank() && !bareName.contains('/')) {
            val byName = options.projectDir.walkTopDown()
                .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" }
                .filter { it.isFile && it.name == bareName && it.path.contains("${File.separator}res${File.separator}") }
                .toList()
            if (byName.size == 1) {
                return Paths.normalizeFile(byName.single().absolutePath, options.projectDir)
            }
        }
        val match = agpResourcePath.find(raw.replace('\\', '/')) ?: return normalized ?: raw
        val suffix = "/src/main/res/${match.groupValues[1]}/${match.groupValues[2]}"
        val module = task?.removePrefix(":")?.substringBeforeLast(":")?.takeIf { it.isNotBlank() && it != task }
        val matches = options.projectDir.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" }
            .filter { it.isFile && it.path.replace('\\', '/').endsWith(suffix) }
            .toList()
        val preferred = module?.let { name ->
            val modulePath = name.replace(':', '/')
            matches.firstOrNull { it.path.replace('\\', '/').contains("/$modulePath/") }
        }
        val chosen = preferred ?: matches.firstOrNull()
        return chosen?.let { Paths.normalizeFile(it.absolutePath, options.projectDir) } ?: normalized ?: raw
    }

    private val xmlParseRow = Regex(
        """ParseError at \[row,col]:\[(\d+),(\d+)]""",
    )
    private val xmlFatal = Regex(
        """\[Fatal Error]\s+([^:]+):(\d+):(\d+):\s+(.*)""",
    )
    private val xmlCompileFile = Regex(
        """Failed to compile resource file:\s+([^:]+?)(?::\s|\s*\.|$)""",
    )

    private fun xmlParseError(
        line: String,
        lines: List<String>,
        index: Int,
        options: ParseOptions,
        currentTask: String?,
    ): Failure? {
        val window = lines.drop(index).take(4).joinToString("\n")
        val fatal = xmlFatal.find(line)
        val parse = xmlParseRow.find(window)
        if (fatal == null && parse == null && !line.contains("XMLStreamException") && !line.contains("Failed to compile resource file")) {
            return null
        }
        if (fatal == null && parse == null) return null
        val rawFile = fatal?.groupValues?.get(1)
            ?: xmlCompileFile.find(window)?.groupValues?.get(1)
            ?: xmlCompileFile.find(line)?.groupValues?.get(1)
        val file = rawFile?.let { resolveAaptFile(it.trim(), options, currentTask) }
        val lineNo = fatal?.groupValues?.get(2)?.toIntOrNull() ?: parse?.groupValues?.get(1)?.toIntOrNull()
        val column = fatal?.groupValues?.get(3)?.toIntOrNull() ?: parse?.groupValues?.get(2)?.toIntOrNull()
        val message = fatal?.groupValues?.get(4)?.trim()
            ?: lines.getOrNull(index + 1)?.trim()?.removePrefix("Message:")?.trim()
            ?: "XML resource parse error"
        return Failure(
            kind = aaptKind(file),
            task = currentTask ?: taskFromNearby(lines, index),
            file = file,
            line = lineNo,
            column = column,
            message = message,
            hint = aaptHint(file, message, nearbyResourceName(message, options)),
            rawExcerpt = Paths.excerpt(collectBlock(lines, index, 4)),
        )
    }

    private fun aaptKind(file: String?): String =
        if (file?.replace('\\', '/')?.endsWith("AndroidManifest.xml") == true) "manifest" else "aapt"

    private fun aaptHint(file: String?, message: String, nearby: String?): String {
        val base = if (aaptKind(file) == "manifest" && !message.contains("resource ", ignoreCase = true)) {
            Hints.forManifest(message)
        } else {
            Hints.forAapt(message, nearby)
        }
        return base
    }

    private val resourceNameAttr = Regex("""\bname\s*=\s*"([A-Za-z0-9_.]+)"""")
    private val missingResourceName = Regex("""resource\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.]+)\b""")

    private fun nearbyResourceName(message: String, options: ParseOptions): String? {
        val missing = missingResourceName.find(message)?.groupValues?.get(2) ?: return null
        val names = linkedSetOf<String>()
        options.projectDir.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" }
            .filter { it.isFile && it.extension == "xml" && it.path.contains("${File.separator}res${File.separator}") }
            .forEach { file ->
                resourceNameAttr.findAll(file.readText()).forEach { names += it.groupValues[1] }
            }
        return names
            .filter { it != missing }
            .map { it to levenshtein(missing, it) }
            .filter { (name, distance) ->
                distance in 1..5 || (missing.take(4) == name.take(4) && missing.take(4).length == 4)
            }
            .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
            ?.first
    }

    private fun levenshtein(left: String, right: String): Int {
        val a = left.lowercase()
        val b = right.lowercase()
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            for (j in prev.indices) prev[j] = cur[j]
        }
        return prev[b.length]
    }

    private fun findManifestFile(options: ParseOptions): String? {
        val matches = options.projectDir.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" }
            .filter { it.isFile && it.name == "AndroidManifest.xml" && it.path.contains("${java.io.File.separator}src${java.io.File.separator}") }
            .toList()
        val main = matches.firstOrNull { it.path.contains("${java.io.File.separator}main${java.io.File.separator}") }
        return (main ?: matches.firstOrNull())?.let { Paths.normalizeFile(it.absolutePath, options.projectDir) }
    }
}
