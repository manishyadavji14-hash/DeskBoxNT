package io.deskboxnt.provisioning.catalog

import android.content.Context
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import org.json.JSONObject
import java.net.URI
import java.util.Locale

class ImageCatalog private constructor(
    val version: String,
    val images: List<ArtifactSpec>,
) {
    fun defaultImage(): ArtifactSpec = images.firstOrNull()
        ?: throw ProvisioningException(FailureCode.CATALOG_INVALID, "The image catalog is empty")

    fun byId(id: String): ArtifactSpec = images.firstOrNull { it.id == id }
        ?: throw ProvisioningException(FailureCode.CATALOG_INVALID, "Unknown image: $id")

    companion object {
        private val allowedHosts = setOf("dl.delivery.mp.microsoft.com")
        private val shaPattern = Regex("^[0-9a-f]{64}$")

        fun load(context: Context): ImageCatalog {
            val text = context.assets.open("image-catalog.json").bufferedReader().use { it.readText() }
            return parse(text)
        }

        internal fun parse(text: String): ImageCatalog {
            val root = JSONObject(text)
            require(root.getInt("schema") == 1) { "Unsupported catalog schema" }
            val array = root.getJSONArray("images")
            val images = buildList {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val spec = ArtifactSpec(
                        id = item.getString("id"),
                        displayName = item.getString("displayName"),
                        version = item.getString("version"),
                        build = item.getString("build"),
                        architecture = item.getString("architecture"),
                        language = item.getString("language"),
                        edition = item.getString("edition"),
                        url = item.getString("url"),
                        exactBytes = item.getLong("exactBytes"),
                        expectedExtractedBytes = item.getLong("expectedExtractedBytes"),
                        sha256 = item.getString("sha256").lowercase(Locale.ROOT),
                        cleartextTransportProtectedByPinnedHash =
                            item.optBoolean("cleartextTransportProtectedByPinnedHash", false),
                    )
                    validate(spec)
                    add(spec)
                }
            }
            return ImageCatalog(root.getString("catalogVersion"), images)
        }

        private fun validate(spec: ArtifactSpec) {
            require(spec.id.isNotBlank()) { "Blank artifact id" }
            require(spec.exactBytes > 0) { "Invalid artifact size" }
            require(spec.expectedExtractedBytes > 0) { "Invalid extracted size" }
            require(shaPattern.matches(spec.sha256)) { "Invalid SHA-256" }
            require(spec.architecture.equals("arm64", ignoreCase = true)) { "Only ARM64 images are accepted" }
            val uri = URI(spec.url)
            require(uri.host?.lowercase(Locale.ROOT) in allowedHosts) { "Unapproved image host" }
            require(uri.scheme == "https" ||
                (uri.scheme == "http" && spec.cleartextTransportProtectedByPinnedHash)
            ) { "Insecure image URL without a pinned hash" }
        }
    }
}
