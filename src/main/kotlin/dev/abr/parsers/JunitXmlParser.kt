package dev.abr.parsers

import dev.abr.Failure
import dev.abr.Hints
import dev.abr.ParseOptions
import dev.abr.Paths
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

object JunitXmlParser {
    private val frame = Regex("""^\s*at\s+([\w.$]+)\.([\w$<>]+)\(([^:)]+)(?::(\d+))?\)""")
    private val ignoredPrefixes = listOf(
        "org.junit.",
        "junit.",
        "org.opentest4j.",
        "org.hamcrest.",
        "org.gradle.",
        "java.",
        "javax.",
        "jdk.",
        "sun.",
        "kotlin.",
        "kotlinx.",
        "android.",
        "androidx.",
        "org.robolectric.",
        "worker.org.gradle.",
    )

    fun hasResults(projectDir: File, notBeforeEpochMs: Long? = null): Boolean =
        resultFiles(projectDir, notBeforeEpochMs).isNotEmpty()

    fun parseProject(options: ParseOptions, notBeforeEpochMs: Long? = null): List<Failure> {
        return resultFiles(options.projectDir, notBeforeEpochMs).flatMap { parseFile(it, options) }
    }

    private fun resultFiles(projectDir: File, notBeforeEpochMs: Long? = null): List<File> {
        if (!projectDir.isDirectory) return emptyList()
        return projectDir.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".gradle" }
            .filter { file ->
                file.isFile &&
                    file.extension == "xml" &&
                    file.path.replace('\\', '/').contains("/test-results/") &&
                    file.name.startsWith("TEST-") &&
                    (notBeforeEpochMs == null || file.lastModified() >= notBeforeEpochMs)
            }
            .toList()
    }

    fun parseFile(file: File, options: ParseOptions): List<Failure> {
        if (!file.isFile) return emptyList()
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val doc = factory.newDocumentBuilder().parse(file)
        val cases = doc.getElementsByTagName("testcase")
        val failures = mutableListOf<Failure>()
        val task = inferTask(file, options.projectDir)
        for (i in 0 until cases.length) {
            val testcase = cases.item(i) as Element
            val problem = firstChild(testcase, "failure") ?: firstChild(testcase, "error") ?: continue
            val className = testcase.getAttribute("classname").ifBlank { null }
            val method = testcase.getAttribute("name").ifBlank { null }
            val message = problem.getAttribute("message").ifBlank {
                problem.textContent.lineSequence().firstOrNull()?.trim().orEmpty()
            }.ifBlank { problem.getAttribute("type").ifBlank { "Test failed" } }
            val stack = problem.textContent.orEmpty()
            val location = firstInProjectFrame(stack, options)
            val cause = firstProductionFrame(stack, options)
            failures += Failure(
                kind = "test",
                severity = "error",
                task = task,
                file = location?.file,
                line = location?.line,
                column = null,
                message = compactMessage(message),
                hint = Hints.forTest(message),
                rawExcerpt = Paths.excerpt(
                    buildList {
                        add("${className ?: "Test"}.${method ?: "unknown"}: ${compactMessage(message)}")
                        location?.raw?.let { add(it) }
                        cause?.raw?.let { add(it) }
                    },
                ),
                className = className,
                method = method,
                causeFile = cause?.file,
                causeLine = cause?.line,
            )
        }
        return failures
    }

    private data class Frame(val file: String?, val line: Int?, val raw: String)

    private fun firstInProjectFrame(stack: String, options: ParseOptions): Frame? {
        val frames = stack.lineSequence().mapNotNull { line ->
            val match = frame.find(line) ?: return@mapNotNull null
            Triple(match.groupValues[1], match.groupValues[3], match.groupValues[4].toIntOrNull()) to line.trim()
        }.toList()

        for ((info, raw) in frames) {
            val (className, fileName, line) = info
            if (ignoredPrefixes.any { className.startsWith(it) }) continue
            val resolved = Paths.findSourceFile(options.projectDir, fileName, preferTest = true)
            if (resolved != null) {
                return Frame(resolved, line, raw)
            }
        }
        // Fall back to the first non-framework frame even if the file is missing.
        for ((info, raw) in frames) {
            val (className, fileName, line) = info
            if (ignoredPrefixes.any { className.startsWith(it) }) continue
            return Frame(fileName, line, raw)
        }
        return null
    }

    private fun firstProductionFrame(stack: String, options: ParseOptions): Frame? {
        val frames = stack.lineSequence().mapNotNull { line ->
            val match = frame.find(line) ?: return@mapNotNull null
            Triple(match.groupValues[1], match.groupValues[3], match.groupValues[4].toIntOrNull()) to line.trim()
        }.toList()
        for ((info, raw) in frames) {
            val (className, fileName, line) = info
            if (ignoredPrefixes.any { className.startsWith(it) }) continue
            val resolved = Paths.findSourceFile(options.projectDir, fileName, preferTest = false) ?: continue
            val path = resolved.replace('\\', '/')
            if (path.contains("/src/test") || path.contains("/androidUnitTest") || path.contains("/androidHostTest")) continue
            if (path.contains("/src/main") || path.contains("/src/debug") || path.contains("/src/release")) {
                return Frame(resolved, line, raw)
            }
        }
        return null
    }

    private fun inferTask(file: File, projectDir: File): String? {
        val parts = file.path.replace('\\', '/').split('/')
        val idx = parts.indexOf("test-results")
        if (idx >= 0 && idx + 1 < parts.size) {
            val taskName = parts[idx + 1]
            val module = modulePath(file, projectDir)
            return if (module != null) "$module:$taskName" else taskName
        }
        return null
    }

    private fun modulePath(file: File, projectDir: File): String? {
        val path = file.path.replace('\\', '/')
        val buildIdx = path.lastIndexOf("/build/test-results/")
        if (buildIdx <= 0) return null
        return Paths.gradleModulePath(projectDir, File(path.substring(0, buildIdx)))
    }

    private fun firstChild(element: Element, tag: String): Element? {
        val nodes = element.getElementsByTagName(tag)
        return if (nodes.length > 0) nodes.item(0) as Element else null
    }

    private fun compactMessage(message: String): String {
        val first = message.lineSequence().first().trim()
        return if (first.length <= 400) first else first.take(399) + "…"
    }
}
