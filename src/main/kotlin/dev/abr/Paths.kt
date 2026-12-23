package dev.abr

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object Paths {
    fun normalizeFile(raw: String?, projectDir: File): String? {
        if (raw.isNullOrBlank()) return null
        var value = raw.trim().removeSurrounding("\"").removeSurrounding("'")
        if (value.startsWith("file:")) {
            value = try {
                val uri = URI(value)
                File(uri).path
            } catch (_: Exception) {
                value.removePrefix("file://").removePrefix("file:")
            }
        }
        value = try {
            URLDecoder.decode(value, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            value
        }
        value = value.replace('\\', '/')
        if (!looksLikePath(value)) return null
        val file = File(value)
        val absolute = if (file.isAbsolute) file else File(projectDir, value)
        val projectPath = projectDir.canonicalFile.toPath()
        return try {
            val candidate = absolute.canonicalFile.toPath()
            if (candidate.startsWith(projectPath)) {
                projectPath.relativize(candidate).toString().replace('\\', '/')
            } else {
                candidate.toString().replace('\\', '/')
            }
        } catch (_: Exception) {
            value
        }
    }

    fun gradleModulePath(projectDir: File, moduleDir: File): String? {
        val root = projectDir.canonicalFile.toPath()
        val module = moduleDir.canonicalFile.toPath()
        if (!module.startsWith(root)) return ":" + moduleDir.name
        val relative = root.relativize(module).toString().replace('\\', '/')
        if (relative.isBlank() || relative == ".") return null
        return ":" + relative.replace('/', ':')
    }

    fun lineContaining(projectDir: File, relativeFile: String, needle: String): Int? {
        if (needle.isBlank()) return null
        val file = File(projectDir, relativeFile)
        if (!file.isFile) return null
        file.readLines().forEachIndexed { index, line ->
            if (needle in line) return index + 1
        }
        return null
    }

    fun findSourceFile(projectDir: File, fileName: String, preferTest: Boolean): String? {
        if (fileName.isBlank()) return null
        val matches = mutableListOf<File>()
        projectDir.walkTopDown()
            .onEnter { dir ->
                val name = dir.name
                name != "build" && name != ".gradle" && name != ".git" && name != "node_modules"
            }
            .filter { it.isFile && it.name == fileName }
            .forEach { matches.add(it) }
        if (matches.isEmpty()) return null
        val ranked = matches.sortedWith(
            compareBy<File> { file ->
                val path = file.path.replace('\\', '/')
                when {
                    preferTest && path.contains("/src/test") -> 0
                    preferTest && path.contains("/androidHostTest") -> 0
                    preferTest && path.contains("/androidUnitTest") -> 0
                    !preferTest && path.contains("/src/main") -> 0
                    else -> 1
                }
            }.thenBy { it.path.length },
        )
        return normalizeFile(ranked.first().absolutePath, projectDir)
    }

    fun relativizeInText(text: String, projectDir: File): String {
        val root = projectDir.canonicalFile.absolutePath.replace('\\', '/')
        return text.replace('\\', '/')
            .replace("file://$root/", "")
            .replace("file://$root", ".")
            .replace("$root/", "")
            .replace(root, ".")
    }

    fun looksLikePath(value: String): Boolean {
        if (value.startsWith(">") || value.startsWith("Manifest merger")) return false
        return value.contains('/') || value.endsWith(".kt") || value.endsWith(".kts") ||
            value.endsWith(".java") || value.endsWith(".xml") || value.endsWith(".gradle")
    }

    fun excerpt(lines: List<String>, maxLines: Int = PARSE_EXCERPT_MAX_LINES): String? {
        val cleaned = lines
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .take(maxLines)
        return ReportCompact.capExcerpt(cleaned.joinToString("\n"), maxLines, DRILLDOWN_EXCERPT_MAX_BYTES)
    }
}
