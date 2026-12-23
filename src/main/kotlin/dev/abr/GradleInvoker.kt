package dev.abr

import java.io.File
import java.nio.charset.StandardCharsets

data class GradleInvocation(
    val exitCode: Int,
    val command: List<String>,
    val log: String,
)

object GradleInvoker {
    fun findGradle(projectDir: File): File {
        val wrapper = File(projectDir, "gradlew")
        if (wrapper.isFile) return wrapper
        val pathGradle = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, "gradle") }
            .firstOrNull { it.isFile }
        if (pathGradle != null) return pathGradle
        error("No Gradle wrapper at ${wrapper.absolutePath} and no 'gradle' on PATH")
    }

    fun run(
        projectDir: File,
        tasks: List<String>,
        extraArgs: List<String>,
        initScript: File,
        timingsFile: File,
        logFile: File,
        verbose: Boolean,
        timeoutMs: Long? = null,
    ): GradleInvocation {
        val gradle = findGradle(projectDir)
        if (gradle.name == "gradlew") {
            gradle.setExecutable(true)
        }
        val command = mutableListOf(gradle.absolutePath)
        command += listOf(
            "--daemon",
            "--continue",
            "--console=plain",
            "-I",
            initScript.absolutePath,
            "-Dabr.timingsFile=${timingsFile.absolutePath}",
        )
        command += extraArgs
        command += tasks

        logFile.parentFile?.mkdirs()
        val process = ProcessBuilder(command)
            .directory(projectDir)
            .redirectErrorStream(true)
            .start()

        val output = StringBuilder()
        val reader = Thread {
            process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { input ->
                input.lineSequence().forEach { line ->
                    synchronized(output) { output.appendLine(line) }
                    if (verbose) {
                        System.err.println(line)
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        val finished = if (timeoutMs == null) {
            process.waitFor()
            true
        } else {
            process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        if (!finished) {
            process.destroy()
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            reader.join(1000)
            val log = synchronized(output) { output.toString() } + "\nabr: Gradle timed out after ${timeoutMs}ms\n"
            logFile.writeText(log)
            error("Gradle timed out after ${timeoutMs}ms")
        }
        reader.join()
        val exit = process.exitValue()
        val log = synchronized(output) { output.toString() }
        logFile.writeText(log)
        return GradleInvocation(exitCode = exit, command = command, log = log)
    }

    fun extractInitScript(target: File) {
        val stream = GradleInvoker::class.java.classLoader.getResourceAsStream("abr-timings.init.gradle")
            ?: error("Missing abr-timings.init.gradle resource")
        target.parentFile?.mkdirs()
        stream.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }
}
