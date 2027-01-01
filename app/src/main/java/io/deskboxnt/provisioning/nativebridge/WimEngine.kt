package io.deskboxnt.provisioning.nativebridge

import androidx.annotation.Keep
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProgressUnit
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.WimImageInfo
import io.deskboxnt.provisioning.transfer.OperationControl
import org.json.JSONObject
import java.io.File

interface WimEngine {
    val version: String

    fun inspect(source: File): List<WimImageInfo>

    fun verify(
        source: File,
        control: OperationControl,
        onProgress: (String, Long, Long, ProgressUnit) -> Unit,
    )

    fun extract(
        source: File,
        imageIndex: Int,
        target: File,
        control: OperationControl,
        onProgress: (String, Long, Long, ProgressUnit) -> Unit,
    )

    fun selectProfessional(images: List<WimImageInfo>, spec: ArtifactSpec): WimImageInfo

    /** Flushes every file of the file system that holds [path] to storage (syncfs). */
    fun syncFileSystem(path: File)
}

@Keep
class NativeProgressCallback(
    private val control: OperationControl,
    private val receiver: (String, Long, Long, ProgressUnit) -> Unit,
) {
    @Keep
    fun onProgress(kind: Int, completed: Long, total: Long): Boolean {
        if (control.current() != OperationControl.Request.NONE) return false
        receiver(progressName(kind), completed, total, progressUnit(kind))
        return true
    }

    private fun progressUnit(kind: Int): ProgressUnit = when (kind) {
        1, 3 -> ProgressUnit.FILES
        2, 4 -> ProgressUnit.BYTES
        else -> ProgressUnit.ITEMS
    }

    private fun progressName(kind: Int): String = when (kind) {
        1 -> "Reading file structure"
        2 -> "Extracting Windows files"
        3 -> "Applying file metadata"
        4 -> "Verifying WIM resources"
        else -> "Processing Windows image"
    }
}

class JniWimEngine : WimEngine {
    init {
        System.loadLibrary("wimextract")
    }

    override val version: String
        get() = nativeVersion()

    override fun inspect(source: File): List<WimImageInfo> {
        val root = JSONObject(nativeInspect(source.absolutePath))
        val error = root.optInt("error", 0)
        if (error != 0) throw nativeFailure(error, root.optString("message"))
        val array = root.getJSONArray("images")
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    WimImageInfo(
                        index = item.getInt("index"),
                        name = item.optString("name"),
                        description = item.optString("description"),
                        editionId = item.optString("editionId"),
                        architecture = item.optString("architecture"),
                        language = item.optString("language"),
                        build = item.optString("build"),
                        serviceBuild = item.optString("serviceBuild"),
                        totalBytes = item.optString("totalBytes").toLongOrNull() ?: 0L,
                    ),
                )
            }
        }
    }

    override fun verify(
        source: File,
        control: OperationControl,
        onProgress: (String, Long, Long, ProgressUnit) -> Unit,
    ) {
        val result = nativeVerify(source.absolutePath, NativeProgressCallback(control, onProgress))
        if (result != 0) handleOperationResult(result, control)
    }

    override fun extract(
        source: File,
        imageIndex: Int,
        target: File,
        control: OperationControl,
        onProgress: (String, Long, Long, ProgressUnit) -> Unit,
    ) {
        val result = nativeExtract(
            source.absolutePath,
            imageIndex,
            target.absolutePath,
            NativeProgressCallback(control, onProgress),
        )
        if (result != 0) handleOperationResult(result, control)
    }

    override fun selectProfessional(images: List<WimImageInfo>, spec: ArtifactSpec): WimImageInfo =
        WimImageSelector.selectProfessional(images, spec)

    private fun handleOperationResult(code: Int, control: OperationControl) {
        val request = control.current()
        if (request != OperationControl.Request.NONE) {
            throw io.deskboxnt.provisioning.transfer.OperationStopped(request)
        }
        if (code == WIMLIB_ABORTED) {
            throw ProvisioningException(
                FailureCode.WIM_ERROR,
                "wimlib aborted without an active pause, cancel or timeout request.",
            )
        }
        throw nativeFailure(code, nativeErrorString(code))
    }

    private fun nativeFailure(code: Int, detail: String): ProvisioningException = ProvisioningException(
        FailureCode.WIM_ERROR,
        "wimlib error $code: ${detail.ifBlank { "unknown error" }}",
    )

    private external fun nativeVersion(): String
    private external fun nativeInspect(path: String): String
    private external fun nativeVerify(path: String, callback: NativeProgressCallback): Int
    private external fun nativeExtract(
        path: String,
        imageIndex: Int,
        target: String,
        callback: NativeProgressCallback,
    ): Int
    private external fun nativeErrorString(code: Int): String
    private external fun nativeSyncFs(path: String): Int

    override fun syncFileSystem(path: File) {
        val errno = nativeSyncFs(path.absolutePath)
        if (errno != 0) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not flush the Windows files to storage (errno $errno).")
        }
    }

    companion object {
        private const val WIMLIB_ABORTED = 76
    }
}
