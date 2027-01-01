package io.deskboxnt.provisioning.prepare

import android.util.AtomicFile
import io.deskboxnt.phase3.Arm64PeValidator
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.WimImageInfo
import org.json.JSONObject
import java.io.File

class ImagePreparer {
    fun prepare(
        root: File,
        spec: ArtifactSpec,
        image: WimImageInfo,
        sourceSha256: String,
        wimlibVersion: String,
    ) {
        val windows = findCaseInsensitive(root, "Windows")
            ?: throw ProvisioningException(FailureCode.IMAGE_UNSUPPORTED, "The extracted image has no Windows directory.")
        val system32 = findCaseInsensitive(windows, "System32")
            ?: throw ProvisioningException(FailureCode.IMAGE_UNSUPPORTED, "The extracted image has no System32 directory.")
        val ntdll = findCaseInsensitive(system32, "ntdll.dll")
            ?: throw ProvisioningException(FailureCode.IMAGE_UNSUPPORTED, "The extracted image has no ARM64 ntdll.dll.")
        if (ntdll.length() < 64 * 1024) {
            throw ProvisioningException(FailureCode.IMAGE_UNSUPPORTED, "The extracted ntdll.dll is not plausible.")
        }
        try {
            Arm64PeValidator.validate(ntdll, requireConsole = false)
        } catch (error: IllegalArgumentException) {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "The extracted ntdll.dll is not a valid ARM64 PE32+ image.",
                error,
            )
        }

        val deskBoxDirectory = File(root, ".deskbox")
        val overlayDirectory = File(deskBoxDirectory, "overlay/System32")
        if (!overlayDirectory.mkdirs() && !overlayDirectory.isDirectory) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not create the DeskBox overlay directory.")
        }

        val manifest = JSONObject().apply {
            put("schema", 1)
            put("artifactId", spec.id)
            put("sourceSha256", sourceSha256)
            put("windowsVersion", spec.version)
            put("catalogBuild", spec.build)
            put("imageIndex", image.index)
            put("imageName", image.name)
            put("editionId", image.editionId)
            put("architecture", image.architecture)
            put("language", image.language)
            put("wimlibVersion", wimlibVersion)
            put("engineState", "PHASE_3_CONSOLE_AVAILABLE_FOR_TEST")
            put("ntCorePackaged", true)
            put("guestDriversInjected", false)
            put("licenseBypassApplied", false)
        }
        writeSynced(File(deskBoxDirectory, "provisioning.json"), manifest.toString(2))

        val firstBoot = JSONObject().apply {
            put("schema", 1)
            put("accountBootstrap", "LSASS_NATIVE_FIRST_BOOT")
            put("requestedUser", "user")
            put("oobe", "HOST_MANAGED_AFTER_EXPLICIT_LICENSE_ACCEPTANCE")
            put("activationPolicy", "WINDOWS_DEFAULT_NO_BYPASS")
            put("requiresNtCore", false)
            put("requiresPhase4Desktop", true)
        }
        writeSynced(File(deskBoxDirectory, "first-boot-plan.json"), firstBoot.toString(2))
    }

    private fun findCaseInsensitive(parent: File, name: String): File? =
        parent.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun writeSynced(file: File, content: String) {
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.flush()
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }
}
