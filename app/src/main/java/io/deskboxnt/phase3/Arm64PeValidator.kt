package io.deskboxnt.phase3

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Arm64PeValidator {
    fun validate(file: File) {
        val header = file.inputStream().use { input ->
            val bytes = ByteArray(4096)
            val read = input.read(bytes)
            require(read >= 256) { "The guest test is truncated." }
            bytes
        }
        validateHeader(header)
    }

    internal fun validateHeader(header: ByteArray) {
        require(header.size >= 256) { "The guest test is truncated." }
        require(header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte()) {
            "The guest test has no DOS header."
        }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val peOffset = buffer.getInt(0x3c)
        require(peOffset in 0..(header.size - 24)) { "The guest PE offset is invalid." }
        require(buffer.getInt(peOffset) == 0x00004550) { "The guest test has no PE signature." }
        val machine = buffer.getShort(peOffset + 4).toInt() and 0xffff
        require(machine == IMAGE_FILE_MACHINE_ARM64) {
            "The guest test is machine 0x${machine.toString(16)}, not ARM64."
        }
    }

    private const val IMAGE_FILE_MACHINE_ARM64 = 0xaa64
}
