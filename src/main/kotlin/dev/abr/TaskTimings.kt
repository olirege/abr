package dev.abr

import java.io.File

data class RawTaskTiming(
    val path: String,
    val status: String,
    val durationMs: Long,
    val elapsedMs: Long,
)

object TaskTimings {
    fun read(file: File): List<RawTaskTiming> {
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            RawTaskTiming(
                path = parts[0],
                status = parts[1],
                durationMs = parts[2].toLongOrNull() ?: 0L,
                elapsedMs = parts.getOrNull(3)?.toLongOrNull() ?: (parts[2].toLongOrNull() ?: 0L),
            )
        }
    }
}
