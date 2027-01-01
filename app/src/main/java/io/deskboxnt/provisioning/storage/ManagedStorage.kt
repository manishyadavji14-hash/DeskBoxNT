package io.deskboxnt.provisioning.storage

import android.content.Context
import android.os.StatFs
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

class ManagedStorage(context: Context) {
    private val sourceRoot = File(context.noBackupFilesDir, "images")
    private val windowsRoot = File(context.filesDir, "windows")
    private val stagingRoot = File(windowsRoot, "staging")
    private val generationsRoot = File(windowsRoot, "generations")

    val partialImage: File = File(sourceRoot, "windows.esd.part")
    val verifiedImage: File = File(sourceRoot, "windows.verified.esd")

    init {
        sourceRoot.mkdirs()
        stagingRoot.mkdirs()
        generationsRoot.mkdirs()
    }

    fun stagingGeneration(id: String): File = checkedChild(stagingRoot, id)

    fun generation(id: String): File = checkedChild(generationsRoot, id)

    fun stagingExists(id: String): Boolean = stagingGeneration(id).isDirectory

    fun isPreparedStaging(id: String): Boolean {
        val directory = stagingGeneration(id)
        return File(directory, ".deskbox/provisioning.json").isFile &&
            File(directory, ".deskbox/first-boot-plan.json").isFile
    }

    fun availableBytes(): Long = StatFs(contextPath()).availableBytes

    fun requireCapacity(imageBytes: Long, extractedBytes: Long) {
        val existingImageBytes = maxOf(partialImage.length(), verifiedImage.length())
        val needed = requiredAvailableBytes(imageBytes, extractedBytes, existingImageBytes)
        if (availableBytes() < needed) {
            throw ProvisioningException(
                FailureCode.INSUFFICIENT_STORAGE,
                "Need at least ${formatGiB(needed)} GiB free; ${formatGiB(availableBytes())} GiB is available.",
            )
        }
    }

    fun requireExtractionCapacity(imageTotalBytes: Long) {
        val estimated = if (imageTotalBytes > 0) imageTotalBytes else 10L * GIB
        val needed = estimated + SAFETY_MARGIN
        if (availableBytes() < needed) {
            throw ProvisioningException(
                FailureCode.INSUFFICIENT_STORAGE,
                "The selected Windows edition needs ${formatGiB(needed)} GiB for extraction; ${formatGiB(availableBytes())} GiB is available.",
            )
        }
    }

    fun prepareCleanStaging(id: String): File {
        val directory = stagingGeneration(id)
        deleteTree(directory)
        if (!directory.mkdirs()) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not create the staging directory")
        }
        return directory
    }

    fun commitGeneration(id: String): File {
        val staging = stagingGeneration(id)
        val destination = generation(id)
        if (!staging.isDirectory) {
            throw ProvisioningException(FailureCode.INTERNAL, "The staged Windows root is missing")
        }
        if (destination.exists()) {
            throw ProvisioningException(FailureCode.INTERNAL, "The target generation already exists")
        }
        try {
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(destination.parentFile)
            syncDirectory(staging.parentFile)
        } catch (error: AtomicMoveNotSupportedException) {
            throw ProvisioningException(
                FailureCode.ATOMIC_COMMIT_UNSUPPORTED,
                "This device cannot atomically activate the prepared Windows root.",
                error,
            )
        }
        return destination
    }

    fun discardPartial() {
        if (partialImage.exists() && !partialImage.delete()) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not remove the partial image")
        }
    }

    fun discardVerified() {
        if (verifiedImage.exists() && !verifiedImage.delete()) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not remove the verified image")
        }
    }

    fun discardStaging(id: String?) {
        if (!id.isNullOrBlank()) deleteTree(stagingGeneration(id))
    }

    fun pruneGenerations(keepId: String) {
        generationsRoot.listFiles()?.forEach { candidate ->
            if (candidate.isDirectory && candidate.name != keepId &&
                candidate.name.matches(Regex("^[A-Za-z0-9._-]{1,96}$"))
            ) {
                deleteTree(candidate)
            }
        }
    }

    fun promoteVerifiedImage() {
        if (verifiedImage.exists() && !verifiedImage.delete()) {
            throw ProvisioningException(FailureCode.INTERNAL, "Could not replace the old verified image")
        }
        try {
            Files.move(
                partialImage.toPath(),
                verifiedImage.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (error: AtomicMoveNotSupportedException) {
            throw ProvisioningException(
                FailureCode.ATOMIC_COMMIT_UNSUPPORTED,
                "This device cannot atomically verify the Windows image.",
                error,
            )
        }
    }

    private fun contextPath(): String = windowsRoot.absolutePath

    private fun checkedChild(parent: File, name: String): File {
        require(name.matches(Regex("^[A-Za-z0-9._-]{1,96}$"))) { "Invalid generation id" }
        val child = File(parent, name).canonicalFile
        require(child.parentFile == parent.canonicalFile) { "Generation escaped its parent" }
        return child
    }

    private fun deleteTree(file: File) {
        if (!file.exists()) return
        val canonicalRoot = file.canonicalFile
        require(canonicalRoot.path.startsWith(windowsRoot.canonicalPath + File.separator)) {
            "Refusing to delete outside managed storage"
        }
        Files.walkFileTree(canonicalRoot.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(directory: Path, error: java.io.IOException?): FileVisitResult {
                if (error != null) throw error
                Files.deleteIfExists(directory)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun syncDirectory(directory: File?) {
        if (directory == null) return
        runCatching {
            val fd = android.system.Os.open(directory.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            try {
                android.system.Os.fsync(fd)
            } finally {
                android.system.Os.close(fd)
            }
        }
    }

    private fun formatGiB(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / GIB.toDouble())

    companion object {
        internal const val GIB = 1024L * 1024L * 1024L
        internal const val MINIMUM_TOTAL_CAPACITY = 35L * GIB
        internal const val SAFETY_MARGIN = 1536L * 1024L * 1024L

        internal fun requiredAvailableBytes(
            imageBytes: Long,
            extractedBytes: Long,
            existingImageBytes: Long,
        ): Long {
            val remainingImage = (imageBytes - existingImageBytes).coerceAtLeast(0)
            val operationNeed = remainingImage + extractedBytes + SAFETY_MARGIN
            val totalFloorNeed = (MINIMUM_TOTAL_CAPACITY - existingImageBytes).coerceAtLeast(0)
            return maxOf(operationNeed, totalFloorNeed)
        }
    }
}
