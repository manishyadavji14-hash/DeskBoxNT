package io.deskboxnt.phase3

import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Arm64PeValidatorTest {
    @Test
    fun acceptsBundledArm64Guest() {
        val guest = File("src/main/assets/phase3/phase3-arm64.exe")
        assertTrue("Bundled Phase 3 guest is missing", guest.isFile)
        Arm64PeValidator.validate(guest)
    }

    @Test
    fun acceptsCompleteArm64Pe32PlusHeader() {
        Arm64PeValidator.validateHeader(header(0xaa64))
    }

    @Test
    fun rejectsX64PeHeader() {
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header(0x8664))
        }
    }

    @Test
    fun rejectsPe32InsteadOfPe32Plus() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(OPTIONAL_OFFSET, 0x010b)
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    @Test
    fun rejectsMissingPeSignature() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(PE_OFFSET, 0)
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    @Test
    fun rejectsZeroSections() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putShort(PE_OFFSET + 6, 0)
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    @Test
    fun rejectsSectionRawDataBeyondFile() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(SECTION_OFFSET + 16, 1024)
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    @Test
    fun rejectsDataDirectoryBeyondImage() {
        val header = header(0xaa64)
        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(OPTIONAL_OFFSET + 108, 1)
            putInt(OPTIONAL_OFFSET + 112, 0x1ff0)
            putInt(OPTIONAL_OFFSET + 116, 0x20)
        }
        assertThrows(IllegalArgumentException::class.java) {
            Arm64PeValidator.validateHeader(header)
        }
    }

    private fun header(machine: Int): ByteArray {
        val bytes = ByteArray(1024)
        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x3c, PE_OFFSET)
            putInt(PE_OFFSET, 0x00004550)
            putShort(PE_OFFSET + 4, machine.toShort())
            putShort(PE_OFFSET + 6, 1)
            putShort(PE_OFFSET + 20, OPTIONAL_SIZE.toShort())
            putShort(PE_OFFSET + 22, 0x0002)

            putShort(OPTIONAL_OFFSET, 0x020b)
            putInt(OPTIONAL_OFFSET + 16, 0x1000)
            putInt(OPTIONAL_OFFSET + 32, 0x1000)
            putInt(OPTIONAL_OFFSET + 36, 0x200)
            putInt(OPTIONAL_OFFSET + 56, 0x2000)
            putInt(OPTIONAL_OFFSET + 60, 0x200)
            putShort(OPTIONAL_OFFSET + 68, 3)
            putInt(OPTIONAL_OFFSET + 108, 0)

            putInt(SECTION_OFFSET + 8, 0x1000)
            putInt(SECTION_OFFSET + 12, 0x1000)
            putInt(SECTION_OFFSET + 16, 0x200)
            putInt(SECTION_OFFSET + 20, 0x200)
        }
        return bytes
    }

    companion object {
        private const val PE_OFFSET = 0x80
        private const val OPTIONAL_OFFSET = PE_OFFSET + 24
        private const val OPTIONAL_SIZE = 240
        private const val SECTION_OFFSET = OPTIONAL_OFFSET + OPTIONAL_SIZE
    }
}
