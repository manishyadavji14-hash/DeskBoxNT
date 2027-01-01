package io.deskboxnt.provisioning.transfer

import android.content.ContentResolver
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.RandomAccessFile

class SafImporter(private val contentResolver: ContentResolver) {
    fun import(
        uri: Uri,
        expectedBytes: Long,
        destination: File,
        durableBytes: Long,
        control: OperationControl,
        onCheckpoint: (Long) -> Unit,
        onProgress: (Long, Long) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        val descriptor = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (error: SecurityException) {
            throw ProvisioningException(FailureCode.SAF_GRANT_LOST, "Access to the selected file was lost.", error)
        } catch (error: FileNotFoundException) {
            throw ProvisioningException(FailureCode.SAF_GRANT_LOST, "The selected file no longer exists.", error)
        } ?: throw ProvisioningException(FailureCode.SAF_GRANT_LOST, "The selected file could not be opened.")

        descriptor.use { pfd ->
            val declaredSize = pfd.statSize
            if (declaredSize >= 0 && declaredSize != expectedBytes) {
                throw ProvisioningException(
                    FailureCode.LOCAL_SIZE_MISMATCH,
                    "The selected file is $declaredSize bytes; expected $expectedBytes.",
                )
            }

            RandomAccessFile(destination, "rw").use { output ->
                val length = output.length()
                if (length < durableBytes) {
                    throw ProvisioningException(FailureCode.INTERNAL, "The imported file is shorter than its checkpoint.")
                }
                if (length > durableBytes) output.setLength(durableBytes)

                seekProvider(pfd.fileDescriptor, durableBytes)
                output.seek(durableBytes)
                var offset = durableBytes
                var checkpointBytes = offset
                var checkpointTime = System.nanoTime()
                val buffer = ByteArray(256 * 1024)

                FileInputStream(pfd.fileDescriptor).use { input ->
                    while (offset < expectedBytes) {
                        control.throwIfStopped()
                        val maximum = minOf(buffer.size.toLong(), expectedBytes - offset).toInt()
                        val read = input.read(buffer, 0, maximum)
                        if (read < 0) {
                            throw ProvisioningException(
                                FailureCode.LOCAL_SIZE_MISMATCH,
                                "The selected file ended at $offset of $expectedBytes bytes.",
                            )
                        }
                        output.write(buffer, 0, read)
                        offset += read
                        onProgress(offset, expectedBytes)

                        val now = System.nanoTime()
                        if (offset - checkpointBytes >= CHECKPOINT_BYTES ||
                            now - checkpointTime >= CHECKPOINT_NANOS
                        ) {
                            output.fd.sync()
                            onCheckpoint(offset)
                            checkpointBytes = offset
                            checkpointTime = now
                        }
                    }
                    if (input.read() != -1) {
                        throw ProvisioningException(
                            FailureCode.LOCAL_SIZE_MISMATCH,
                            "The selected file is larger than the trusted image.",
                        )
                    }
                }
                output.fd.sync()
                onCheckpoint(offset)
            }
        }
    }

    private fun seekProvider(descriptor: java.io.FileDescriptor, offset: Long) {
        try {
            Os.lseek(descriptor, offset, OsConstants.SEEK_SET)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ESPIPE && offset == 0L) return
            if (error.errno == OsConstants.ESPIPE) {
                throw ProvisioningException(
                    FailureCode.SAF_NOT_SEEKABLE,
                    "This document provider cannot resume the import. Restart the import from zero.",
                    error,
                )
            }
            throw ProvisioningException(FailureCode.SAF_GRANT_LOST, "Could not seek in the selected file.", error)
        }
    }

    companion object {
        private const val CHECKPOINT_BYTES = 16L * 1024L * 1024L
        private const val CHECKPOINT_NANOS = 5_000_000_000L
    }
}
