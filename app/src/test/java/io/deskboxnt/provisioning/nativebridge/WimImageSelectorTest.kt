package io.deskboxnt.provisioning.nativebridge

import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.WimImageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WimImageSelectorTest {
    private val spec = ArtifactSpec(
        id = "windows",
        displayName = "Windows",
        version = "26H2",
        build = "26300.10251",
        architecture = "arm64",
        language = "en-US",
        edition = "Professional",
        url = "http://dl.delivery.mp.microsoft.com/image.esd",
        exactBytes = 6_439_436_127L,
        expectedExtractedBytes = 29_485_909_784L,
        sha256 = "72a1aa95966f4b077f97a048dcdbdc09166a9bb0b8a43effd384f3976783c77a",
        cleartextTransportProtectedByPinnedHash = true,
    )

    @Test
    fun selectsOnlyExactCatalogMetadata() {
        val selected = WimImageSelector.selectProfessional(listOf(validImage()), spec)
        assertEquals(6, selected.index)
    }

    @Test
    fun rejectsWrongBuild() {
        assertThrows(ProvisioningException::class.java) {
            WimImageSelector.selectProfessional(
                listOf(validImage().copy(serviceBuild = "99999")),
                spec,
            )
        }
    }

    @Test
    fun rejectsAmbiguousProfessionalImages() {
        assertThrows(ProvisioningException::class.java) {
            WimImageSelector.selectProfessional(listOf(validImage(), validImage().copy(index = 7)), spec)
        }
    }

    private fun validImage() = WimImageInfo(
        index = 6,
        name = "Windows 11 Pro",
        description = "Windows 11 Pro",
        editionId = "Professional",
        architecture = "12",
        language = "en-US",
        build = "26300",
        serviceBuild = "10251",
        totalBytes = 29_485_909_784L,
    )
}
