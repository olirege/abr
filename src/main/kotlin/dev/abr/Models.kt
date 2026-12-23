package dev.abr

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

const val SCHEMA_VERSION = "1.3"
const val TOOL_NAME = "abr"
const val TOOL_VERSION = "0.1.1"
const val RAW_EXCERPT_MAX_LINES = 10
const val RAW_EXCERPT_MAX_BYTES = 1024
const val DRILLDOWN_EXCERPT_MAX_LINES = 40
const val DRILLDOWN_EXCERPT_MAX_BYTES = 8192
const val PARSE_EXCERPT_MAX_LINES = 40
const val DEFAULT_MAX_FAILURES = 20
const val DEFAULT_MAX_LOCATIONS = 10

@Serializable
data class AgentReport(
    val schemaVersion: String = SCHEMA_VERSION,
    val tool: String = TOOL_NAME,
    val toolVersion: String = TOOL_VERSION,
    val status: String,
    val projectDir: String,
    val startedAt: String,
    val durationMs: Long,
    val source: String = "gradle",
    val gradle: GradleRun,
    val taskCounts: TaskCounts = TaskCounts(),
    val tasks: List<TaskTiming> = emptyList(),
    val summary: ReportSummary,
    val failures: List<Failure>,
    val logFile: String? = null,
    val timingsFile: String? = null,
)

@Serializable
data class GradleRun(
    val command: List<String>,
    val exitCode: Int,
    val requestedTasks: List<String>,
)

@Serializable
data class TaskTiming(
    val path: String,
    val status: String,
    @Serializable(with = NullableDurationSerializer::class)
    val durationMs: Long? = null,
)

@Serializable
data class TaskCounts(
    val total: Int = 0,
    val failed: Int = 0,
    val executed: Int = 0,
    val upToDate: Int = 0,
    val skipped: Int = 0,
)

@Serializable
data class ReportSummary(
    val failureCount: Int,
    val kinds: Map<String, Int>,
    val truncated: Int = 0,
    val skippedTasks: List<String> = emptyList(),
)

@Serializable
data class FailureLocation(
    val file: String? = null,
    val line: Int? = null,
    val column: Int? = null,
)

@Serializable
data class Failure(
    val kind: String,
    val severity: String = "error",
    val task: String? = null,
    val file: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val message: String,
    val hint: String? = null,
    val rawExcerpt: String? = null,
    val className: String? = null,
    val method: String? = null,
    val ruleId: String? = null,
    val count: Int? = null,
    val locations: List<FailureLocation>? = null,
    val locationsTruncated: Int? = null,
    val causeFile: String? = null,
    val causeLine: Int? = null,
)

data class ParseOptions(
    val projectDir: java.io.File,
    val includeWarnings: Boolean = false,
)

data class ReportLimits(
    val includeTimings: Boolean = false,
    val maxFailures: Int = DEFAULT_MAX_FAILURES,
    val excerptLines: Int = RAW_EXCERPT_MAX_LINES,
    val excerptBytes: Int = RAW_EXCERPT_MAX_BYTES,
    val maxLocations: Int = DEFAULT_MAX_LOCATIONS,
)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object NullableDurationSerializer : KSerializer<Long?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("durationMs", PrimitiveKind.LONG).nullable

    override fun serialize(encoder: Encoder, value: Long?) {
        if (value == null) encoder.encodeNull() else encoder.encodeLong(value)
    }

    override fun deserialize(decoder: Decoder): Long? {
        return if (decoder.decodeNotNullMark()) decoder.decodeLong() else {
            decoder.decodeNull()
            null
        }
    }
}
