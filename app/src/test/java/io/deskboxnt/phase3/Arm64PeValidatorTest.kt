package io.deskboxnt.phase3

import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Arm64PeValidatorTest {
    @Test
    fun acceptsArm64PeHeader() {
        Arm64PeValidator.validateHeader(header(0xaa64))
    }

    @Test
    fun rejectsX64PeHeader() {
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header(0x8664))
        }
    }

    @Test
    fun rejectsMissingPeSignature() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(0x80, 0)
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    private fun header(machine: Int): ByteArray {
        val bytes = ByteArray(512)
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x3c, 0x80)
            putInt(0x80, 0x00004550)
            putShort(0x84, machine.toShort())
        }
        return bytes
    }
}
