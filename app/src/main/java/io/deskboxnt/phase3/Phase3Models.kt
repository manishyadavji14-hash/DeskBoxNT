package io.deskboxnt.phase3

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

enum class Phase3Status {
    IDLE,
    RUNNING,
    STOPPING,
    PASSED,
    FAILED,
    TIMED_OUT,
}

data class Phase3TestState(
    val status: Phase3Status = Phase3Status.IDLE,
    val message: String = "",
    val output: String = "",
    val exitCode: Int? = null,
    val durationMillis: Long = 0,
)

class Phase3StateStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "phase3-state-v1.json"))
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<Phase3TestState> = mutable.asStateFlow()

    @Synchronized
    fun set(value: Phase3TestState) {
        val persisted = if (value.status == Phase3Status.RUNNING) value else value.copy(output = value.output.takeLast(4096))
        val stream = file.startWrite()
        try {
            val writer = stream.writer()
            writer.write(JSONObject().apply {
                put("schema", 1)
                put("status", persisted.status.name)
                put("message", persisted.message)
                put("output", persisted.output)
                put("exitCode", persisted.exitCode ?: JSONObject.NULL)
                put("durationMillis", persisted.durationMillis)
            }.toString())
            writer.flush()
            file.finishWrite(stream)
            mutable.value = persisted
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun read(): Phase3TestState {
        if (!file.baseFile.isFile) return Phase3TestState()
        return try {
            val json = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
            val status = Phase3Status.entries.firstOrNull { it.name == json.optString("status") }
                ?: Phase3Status.FAILED
            if (status == Phase3Status.RUNNING || status == Phase3Status.STOPPING) {
                Phase3TestState(
                    status = Phase3Status.FAILED,
                    message = "The previous native test was interrupted when the Android process ended.",
                )
            } else {
                Phase3TestState(
                    status = status,
                    message = json.optString("message"),
                    output = json.optString("output"),
                    exitCode = if (json.isNull("exitCode")) null else json.optInt("exitCode"),
                    durationMillis = json.optLong("durationMillis"),
                )
            }
        } catch (_: Exception) {
            Phase3TestState(
                status = Phase3Status.FAILED,
                message = "The saved Phase 3 result could not be read.",
            )
        }
    }
}

data class NtCoreResult(
    val passed: Boolean,
    val timedOut: Boolean,
    val exitCode: Int,
    val output: String,
    val durationMillis: Long,
    val hostStderrFile: String,
)
