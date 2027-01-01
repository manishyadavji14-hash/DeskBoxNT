package io.deskboxnt.provisioning.state

import android.content.Context
import android.util.AtomicFile
import io.deskboxnt.provisioning.model.ProgressUnit
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import io.deskboxnt.provisioning.model.SourceKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

class ProvisioningStateStore(context: Context) {
    private val lock = Any()
    private val file = AtomicFile(File(context.filesDir, "provisioning-state-v1.json"))
    private val mutableState = MutableStateFlow(readState())
    private var lastProgressNanos = 0L

    val state: StateFlow<ProvisioningState> = mutableState.asStateFlow()

    fun snapshot(): ProvisioningState = mutableState.value

    fun update(
        persist: Boolean = true,
        transform: (ProvisioningState) -> ProvisioningState,
    ): ProvisioningState = synchronized(lock) {
        val next = transform(mutableState.value)
        if (persist) writeState(next)
        mutableState.value = next
        next
    }

    /**
     * Applies a transition in memory first and then tries to persist it. Used for pause, cancel and failure, which must still
     * take effect when the disk is full; returns whether the state reached storage.
     */
    fun updateBestEffort(transform: (ProvisioningState) -> ProvisioningState): Boolean = synchronized(lock) {
        val next = transform(mutableState.value)
        mutableState.value = next
        try {
            writeState(next)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun replace(next: ProvisioningState): ProvisioningState = synchronized(lock) {
        writeState(next)
        mutableState.value = next
        next
    }

    fun publishProgress(
        label: String,
        done: Long,
        total: Long,
        unit: ProgressUnit = ProgressUnit.BYTES,
    ) = synchronized(lock) {
        val current = mutableState.value
        val now = System.nanoTime()
        val force = label != current.progressLabel ||
            unit != current.progressUnit ||
            done == 0L ||
            (total > 0L && done >= total) ||
            now - lastProgressNanos >= PROGRESS_INTERVAL_NANOS
        if (!force) return@synchronized
        lastProgressNanos = now
        mutableState.value = current.copy(
            progressLabel = label,
            progressUnit = unit,
            progressDone = done,
            progressTotal = total,
        )
    }

    private fun readState(): ProvisioningState {
        if (!file.baseFile.isFile) return ProvisioningState()
        return try {
            file.openRead().bufferedReader().use { decode(JSONObject(it.readText())) }
        } catch (_: Exception) {
            ProvisioningState(
                phase = ProvisioningPhase.FAILED,
                failureCode = "STATE_FILE_DAMAGED",
                failureDetail = "The saved setup state could not be read.",
            )
        }
    }

    private fun writeState(state: ProvisioningState) {
        file.baseFile.parentFile?.mkdirs()
        val stream = file.startWrite()
        try {
            val writer = stream.writer()
            writer.write(encode(state).toString())
            writer.flush()
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun encode(state: ProvisioningState): JSONObject = JSONObject().apply {
        put("schema", state.schema)
        put("operationId", state.operationId)
        put("phase", state.phase.name)
        put("desiredRunning", state.desiredRunning)
        put("sourceKind", state.sourceKind?.name ?: JSONObject.NULL)
        put("artifactId", state.artifactId)
        put("sourceUri", state.sourceUri ?: JSONObject.NULL)
        put("allowMetered", state.allowMetered)
        put("expectedBytes", state.expectedBytes)
        put("expectedSha256", state.expectedSha256)
        put("wimVerified", state.wimVerified)
        put("durableBytes", state.durableBytes)
        put("strongEtag", state.strongEtag ?: JSONObject.NULL)
        put("lastModified", state.lastModified ?: JSONObject.NULL)
        put("progressLabel", state.progressLabel)
        put("progressUnit", state.progressUnit.name)
        put("progressDone", state.progressDone)
        put("progressTotal", state.progressTotal)
        put("selectedImageIndex", state.selectedImageIndex)
        put("selectedImageName", state.selectedImageName)
        put("stagingGeneration", state.stagingGeneration ?: JSONObject.NULL)
        put("activeGeneration", state.activeGeneration ?: JSONObject.NULL)
        put("failureCode", state.failureCode ?: JSONObject.NULL)
        put("failureDetail", state.failureDetail ?: JSONObject.NULL)
    }

    private fun decode(json: JSONObject): ProvisioningState = ProvisioningState(
        schema = json.optInt("schema", 1),
        operationId = json.optString("operationId"),
        phase = enumValueOrDefault(json.optString("phase"), ProvisioningPhase.IDLE),
        desiredRunning = json.optBoolean("desiredRunning", false),
        sourceKind = json.optNullableString("sourceKind")?.let {
            enumValueOrDefault<SourceKind>(it, SourceKind.DIRECT)
        },
        artifactId = json.optString("artifactId"),
        sourceUri = json.optNullableString("sourceUri"),
        allowMetered = json.optBoolean("allowMetered", false),
        expectedBytes = json.optLong("expectedBytes", 0),
        expectedSha256 = json.optString("expectedSha256"),
        wimVerified = json.optBoolean("wimVerified", false),
        durableBytes = json.optLong("durableBytes", 0),
        strongEtag = json.optNullableString("strongEtag"),
        lastModified = json.optNullableString("lastModified"),
        progressLabel = json.optString("progressLabel"),
        progressUnit = enumValueOrDefault(json.optString("progressUnit"), ProgressUnit.BYTES),
        progressDone = json.optLong("progressDone", 0),
        progressTotal = json.optLong("progressTotal", 0),
        selectedImageIndex = json.optInt("selectedImageIndex", 0),
        selectedImageName = json.optString("selectedImageName"),
        stagingGeneration = json.optNullableString("stagingGeneration"),
        activeGeneration = json.optNullableString("activeGeneration"),
        failureCode = json.optNullableString("failureCode"),
        failureDetail = json.optNullableString("failureDetail"),
    )

    private inline fun <reified T : Enum<T>> enumValueOrDefault(value: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == value } ?: default

    private fun JSONObject.optNullableString(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

    companion object {
        private const val PROGRESS_INTERVAL_NANOS = 200_000_000L
    }
}
