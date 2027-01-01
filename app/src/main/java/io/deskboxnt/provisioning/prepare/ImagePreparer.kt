package io.deskboxnt.provisioning.prepare

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.WimImageInfo
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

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
        FileOutputStream(file).use { output ->
            output.write(content.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }
}
