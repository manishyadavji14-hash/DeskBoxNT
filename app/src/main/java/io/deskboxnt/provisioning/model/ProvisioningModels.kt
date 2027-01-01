package io.deskboxnt.provisioning.model

enum class ProvisioningPhase {
    IDLE,
    CONFIGURED,
    TRANSFERRING,
    VERIFYING,
    VERIFIED,
    INSPECTING,
    EXTRACTING,
    PREPARING,
    COMMITTING,
    COMPLETE,
    PAUSED,
    CANCELLING,
    FAILED,
    CANCELLED,
}

enum class SourceKind {
    DIRECT,
    LOCAL_IMPORT,
}

enum class ProgressUnit {
    BYTES,
    FILES,
    ITEMS,
}

data class ArtifactSpec(
    val id: String,
    val displayName: String,
    val version: String,
    val build: String,
    val architecture: String,
    val language: String,
    val edition: String,
    val url: String,
    val exactBytes: Long,
    val expectedExtractedBytes: Long,
    val sha256: String,
    val cleartextTransportProtectedByPinnedHash: Boolean,
)

data class WimImageInfo(
    val index: Int,
    val name: String,
    val description: String,
    val editionId: String,
    val architecture: String,
    val language: String,
    val build: String,
    val serviceBuild: String,
    val totalBytes: Long,
)

data class ProvisioningState(
    val schema: Int = 1,
    val operationId: String = "",
    val phase: ProvisioningPhase = ProvisioningPhase.IDLE,
    val desiredRunning: Boolean = false,
    val sourceKind: SourceKind? = null,
    val artifactId: String = "",
    val sourceUri: String? = null,
    val allowMetered: Boolean = false,
    val expectedBytes: Long = 0,
    val expectedSha256: String = "",
    val wimVerified: Boolean = false,
    val durableBytes: Long = 0,
    val strongEtag: String? = null,
    val lastModified: String? = null,
    val progressLabel: String = "",
    val progressUnit: ProgressUnit = ProgressUnit.BYTES,
    val progressDone: Long = 0,
    val progressTotal: Long = 0,
    val selectedImageIndex: Int = 0,
    val selectedImageName: String = "",
    val stagingGeneration: String? = null,
    val activeGeneration: String? = null,
    val failureCode: String? = null,
    val failureDetail: String? = null,
) {
    val fraction: Float
        get() = if (progressTotal > 0) {
            (progressDone.toDouble() / progressTotal.toDouble()).coerceIn(0.0, 1.0).toFloat()
        } else 0f

    val terminal: Boolean
        get() = phase == ProvisioningPhase.COMPLETE ||
            phase == ProvisioningPhase.FAILED ||
            phase == ProvisioningPhase.CANCELLED
}

object FailureCode {
    const val CATALOG_INVALID = "CATALOG_INVALID"
    const val METERED_NETWORK = "METERED_NETWORK"
    const val INSUFFICIENT_STORAGE = "INSUFFICIENT_STORAGE"
    const val REMOTE_UNAVAILABLE = "REMOTE_UNAVAILABLE"
    const val REMOTE_CHANGED = "REMOTE_CHANGED_OR_RANGE_UNSUPPORTED"
    const val REMOTE_SIZE_MISMATCH = "REMOTE_SIZE_MISMATCH"
    const val INVALID_RANGE = "INVALID_RANGE_RESPONSE"
    const val REMOTE_TRUNCATED = "REMOTE_TRUNCATED"
    const val REMOTE_OVERRUN = "REMOTE_OVERRUN"
    const val UNEXPECTED_ENCODING = "UNEXPECTED_CONTENT_ENCODING"
    const val SAF_GRANT_LOST = "SAF_GRANT_LOST"
    const val SAF_NOT_SEEKABLE = "SAF_NOT_SEEKABLE"
    const val LOCAL_SIZE_MISMATCH = "LOCAL_SIZE_MISMATCH"
    const val SHA256_MISMATCH = "SHA256_MISMATCH"
    const val IMAGE_UNSUPPORTED = "IMAGE_UNSUPPORTED"
    const val WIM_ERROR = "WIM_ERROR"
    const val EXTRACTION_CANCELLED = "EXTRACTION_CANCELLED"
    const val ATOMIC_COMMIT_UNSUPPORTED = "ATOMIC_COMMIT_UNSUPPORTED"
    const val DATA_SYNC_TIME_LIMIT = "DATA_SYNC_TIME_LIMIT"
    const val CANCELLED = "CANCELLED"
    const val INTERNAL = "INTERNAL_ERROR"
}

class ProvisioningException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
