package io.deskboxnt.provisioning.nativebridge

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.WimImageInfo

object WimImageSelector {
    fun selectProfessional(images: List<WimImageInfo>, spec: ArtifactSpec): WimImageInfo {
        val matching = images.filter { it.editionId.equals(spec.edition, ignoreCase = true) }
        if (matching.size != 1) {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "Expected exactly one ${spec.edition} image; found ${matching.size}.",
            )
        }
        val selected = matching.single()
        if (!selected.architecture.equals("arm64", ignoreCase = true) && selected.architecture != "12") {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "Image ${selected.index} is ${selected.architecture.ifBlank { "an unknown architecture" }}, not ARM64.",
            )
        }
        val reportedBuild = "${selected.build}.${selected.serviceBuild}"
        if (reportedBuild != spec.build) {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "Image build $reportedBuild does not match catalog build ${spec.build}.",
            )
        }
        if (!selected.language.equals(spec.language, ignoreCase = true)) {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "Image language ${selected.language.ifBlank { "unknown" }} does not match ${spec.language}.",
            )
        }
        if (selected.totalBytes != spec.expectedExtractedBytes) {
            throw ProvisioningException(
                FailureCode.IMAGE_UNSUPPORTED,
                "Image size metadata ${selected.totalBytes} does not match ${spec.expectedExtractedBytes}.",
            )
        }
        return selected
    }
}
