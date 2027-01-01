package io.deskboxnt.provisioning.verify

import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.transfer.OperationControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class Sha256VerifierTest {
    @Test
    fun acceptsExactDigestAndSize() {
        val file = temporaryFile("DeskBoxNT verified image")
        try {
            Sha256Verifier().verify(
                file,
                file.length(),
                sha256(file.readBytes()),
                OperationControl(),
            ) { _, _ -> }
        } finally {
            file.delete()
        }
    }

    @Test
    fun rejectsDigestMismatch() {
        val file = temporaryFile("wrong image")
        try {
            val error = assertThrows(ProvisioningException::class.java) {
                Sha256Verifier().verify(
                    file,
                    file.length(),
                    "00".repeat(32),
                    OperationControl(),
                ) { _, _ -> }
            }
            assertEquals(FailureCode.SHA256_MISMATCH, error.code)
        } finally {
            file.delete()
        }
    }

    private fun temporaryFile(content: String): File =
        File.createTempFile("deskboxnt", ".esd").apply { writeText(content) }

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") {
            "%02x".format(it.toInt() and 0xff)
        }
}
