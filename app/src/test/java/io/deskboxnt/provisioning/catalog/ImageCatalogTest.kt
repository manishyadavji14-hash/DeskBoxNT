package io.deskboxnt.provisioning.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ImageCatalogTest {
    @Test
    fun parsesTrustedMicrosoftArtifact() {
        val catalog = ImageCatalog.parse(catalogJson("http://dl.delivery.mp.microsoft.com/image.esd", true))
        val image = catalog.defaultImage()
        assertEquals(6_439_436_127L, image.exactBytes)
        assertEquals("Professional", image.edition)
    }

    @Test
    fun rejectsUnapprovedHost() {
        assertThrows(IllegalArgumentException::class.java) {
            ImageCatalog.parse(catalogJson("https://example.com/image.esd", false))
        }
    }

    @Test
    fun rejectsUnpinnedCleartextTransport() {
        assertThrows(IllegalArgumentException::class.java) {
            ImageCatalog.parse(catalogJson("http://dl.delivery.mp.microsoft.com/image.esd", false))
        }
    }

    private fun catalogJson(url: String, cleartextPinned: Boolean): String = """
        {
          "schema": 1,
          "catalogVersion": "test",
          "images": [{
            "id": "test-image",
            "displayName": "Test image",
            "version": "26H2",
            "build": "26300.10251",
            "architecture": "arm64",
            "language": "en-US",
            "edition": "Professional",
            "url": "$url",
            "exactBytes": 6439436127,
            "expectedExtractedBytes": 29485909784,
            "sha256": "72a1aa95966f4b077f97a048dcdbdc09166a9bb0b8a43effd384f3976783c77a",
            "cleartextTransportProtectedByPinnedHash": $cleartextPinned
          }]
        }
    """.trimIndent()
}
