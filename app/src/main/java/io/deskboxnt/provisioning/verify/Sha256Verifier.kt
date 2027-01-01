package io.deskboxnt.provisioning.verify

import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.transfer.OperationControl
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

class Sha256Verifier {
    fun verify(
        file: File,
        expectedBytes: Long,
        expectedHex: String,
        control: OperationControl,
        onProgress: (Long, Long) -> Unit,
    ) {
        if (file.length() != expectedBytes) {
            throw ProvisioningException(
                FailureCode.LOCAL_SIZE_MISMATCH,
                "The image is ${file.length()} bytes; expected $expectedBytes.",
            )
        }
        val expected = decodeHex(expectedHex)
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        val buffer = ByteArray(1024 * 1024)
        FileInputStream(file).buffered(buffer.size).use { input ->
            while (true) {
                control.throwIfStopped()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                done += read
                onProgress(done, expectedBytes)
            }
        }
        if (!MessageDigest.isEqual(digest.digest(), expected)) {
            throw ProvisioningException(
                FailureCode.SHA256_MISMATCH,
                "The downloaded image does not match the trusted SHA-256.",
            )
        }
    }

    companion object {
        fun decodeHex(value: String): ByteArray {
            require(value.length == 64 && value.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                "Invalid SHA-256"
            }
            return ByteArray(32) { index ->
                value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }
    }
}
