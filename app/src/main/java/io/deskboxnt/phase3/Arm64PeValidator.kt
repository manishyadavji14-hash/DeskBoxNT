package io.deskboxnt.phase3

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Arm64PeValidator {
    fun validate(file: File, requireConsole: Boolean = true) {
        require(file.isFile && file.length() >= MINIMUM_HEADER_BYTES) { "The PE file is truncated." }
        val size = minOf(file.length(), MAXIMUM_HEADER_BYTES.toLong()).toInt()
        val header = ByteArray(size)
        RandomAccessFile(file, "r").use { it.readFully(header) }
        validateHeader(header, requireConsole, file.length())
    }

    internal fun validateHeader(
        header: ByteArray,
        requireConsole: Boolean = true,
        fileSize: Long = header.size.toLong(),
    ) {
        require(header.size >= MINIMUM_HEADER_BYTES && fileSize >= MINIMUM_HEADER_BYTES) {
            "The PE file is truncated."
        }
        require(header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte()) {
            "The PE file has no DOS header."
        }

        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val peOffset = buffer.getInt(0x3c)
        require(peOffset >= DOS_HEADER_BYTES && peOffset <= header.size - PE_SIGNATURE_AND_COFF_BYTES) {
            "The PE offset is invalid."
        }
        require(buffer.getInt(peOffset) == PE_SIGNATURE) { "The file has no PE signature." }

        val machine = buffer.u16(peOffset + 4)
        require(machine == IMAGE_FILE_MACHINE_ARM64) {
            "The PE machine is 0x${machine.toString(16)}, not ARM64."
        }
        val sectionCount = buffer.u16(peOffset + 6)
        require(sectionCount in 1..MAXIMUM_SECTION_COUNT) { "The PE section count is invalid." }
        val optionalSize = buffer.u16(peOffset + 20)
        val characteristics = buffer.u16(peOffset + 22)
        require(characteristics and IMAGE_FILE_EXECUTABLE_IMAGE != 0) { "The PE is not executable." }

        val optionalOffset = peOffset + PE_SIGNATURE_AND_COFF_BYTES
        require(optionalSize >= PE32_PLUS_FIXED_BYTES && optionalOffset <= header.size - optionalSize) {
            "The PE32+ optional header is truncated."
        }
        require(buffer.u16(optionalOffset) == PE32_PLUS_MAGIC) { "The PE is not PE32+." }

        val sectionAlignment = buffer.u32(optionalOffset + 32)
        val fileAlignment = buffer.u32(optionalOffset + 36)
        require(sectionAlignment.isPowerOfTwo() && fileAlignment.isPowerOfTwo()) {
            "The PE section or file alignment is invalid."
        }
        require(sectionAlignment >= fileAlignment) { "The PE file alignment exceeds section alignment." }
        if (sectionAlignment < PAGE_BYTES) {
            require(fileAlignment == sectionAlignment) {
                "Small PE section alignment must equal file alignment."
            }
        } else {
            require(fileAlignment in MINIMUM_FILE_ALIGNMENT..MAXIMUM_FILE_ALIGNMENT) {
                "The PE file alignment is outside the supported range."
            }
        }

        val entryPoint = buffer.u32(optionalOffset + 16)
        val sizeOfImage = buffer.u32(optionalOffset + 56)
        val sizeOfHeaders = buffer.u32(optionalOffset + 60)
        require(sizeOfImage > 0 && sizeOfImage % sectionAlignment == 0L) {
            "The PE image size is invalid."
        }
        require(entryPoint == 0L || entryPoint < sizeOfImage) { "The PE entry point is outside the image." }
        require(sizeOfHeaders > 0 && sizeOfHeaders % fileAlignment == 0L) {
            "The PE header size is invalid."
        }
        require(sizeOfHeaders <= fileSize && sizeOfHeaders <= header.size.toLong()) {
            "The PE headers extend beyond the file or validation limit."
        }

        if (requireConsole) {
            val subsystem = buffer.u16(optionalOffset + 68)
            require(subsystem == IMAGE_SUBSYSTEM_WINDOWS_CUI) {
                "The PE subsystem is $subsystem, not Windows console."
            }
        }

        val directoryCount = buffer.u32(optionalOffset + 108)
        require(directoryCount <= IMAGE_NUMBEROF_DIRECTORY_ENTRIES) {
            "The PE declares too many data directories."
        }
        val directoryBytes = directoryCount * DATA_DIRECTORY_BYTES
        require(PE32_PLUS_FIXED_BYTES.toLong() + directoryBytes <= optionalSize.toLong()) {
            "The PE data-directory table is truncated."
        }
        repeat(directoryCount.toInt()) { index ->
            val offset = optionalOffset + PE32_PLUS_FIXED_BYTES + index * DATA_DIRECTORY_BYTES
            val address = buffer.u32(offset)
            val size = buffer.u32(offset + 4)
            if (size == 0L) return@repeat
            require(address > 0L) { "PE data directory $index has no address." }
            val limit = if (index == IMAGE_DIRECTORY_ENTRY_SECURITY) fileSize else sizeOfImage
            require(address <= limit && size <= limit - address) {
                "PE data directory $index extends beyond its address space."
            }
        }

        val sectionTableOffset = optionalOffset + optionalSize
        val sectionTableBytes = sectionCount.toLong() * SECTION_HEADER_BYTES
        require(sectionTableOffset.toLong() <= sizeOfHeaders - sectionTableBytes) {
            "The PE section table extends beyond SizeOfHeaders."
        }
        require(sectionTableOffset.toLong() + sectionTableBytes <= header.size.toLong()) {
            "The PE section table is truncated."
        }

        repeat(sectionCount) { index ->
            val offset = sectionTableOffset + index * SECTION_HEADER_BYTES
            val virtualSize = buffer.u32(offset + 8)
            val virtualAddress = buffer.u32(offset + 12)
            val rawSize = buffer.u32(offset + 16)
            val rawOffset = buffer.u32(offset + 20)

            if (virtualSize > 0L || rawSize > 0L) {
                require(virtualAddress > 0L && virtualAddress % sectionAlignment == 0L) {
                    "PE section $index has an invalid virtual address."
                }
                val mappedSize = maxOf(virtualSize, rawSize)
                require(virtualAddress <= sizeOfImage && mappedSize <= sizeOfImage - virtualAddress) {
                    "PE section $index extends beyond SizeOfImage."
                }
            }
            if (rawSize > 0L) {
                require(rawOffset >= sizeOfHeaders && rawOffset % fileAlignment == 0L) {
                    "PE section $index has an invalid raw-data offset."
                }
                require(rawOffset <= fileSize && rawSize <= fileSize - rawOffset) {
                    "PE section $index raw data extends beyond the file."
                }
            }
        }
    }

    private fun ByteBuffer.u16(offset: Int): Int = getShort(offset).toInt() and 0xffff
    private fun ByteBuffer.u32(offset: Int): Long = getInt(offset).toLong() and 0xffff_ffffL
    private fun Long.isPowerOfTwo(): Boolean = this > 0L && this and (this - 1L) == 0L

    private const val MINIMUM_HEADER_BYTES = 256
    private const val MAXIMUM_HEADER_BYTES = 1024 * 1024
    private const val DOS_HEADER_BYTES = 64
    private const val PE_SIGNATURE_AND_COFF_BYTES = 24
    private const val PE_SIGNATURE = 0x00004550
    private const val PE32_PLUS_FIXED_BYTES = 112
    private const val DATA_DIRECTORY_BYTES = 8
    private const val SECTION_HEADER_BYTES = 40
    private const val MAXIMUM_SECTION_COUNT = 96
    private const val PAGE_BYTES = 4096L
    private const val MINIMUM_FILE_ALIGNMENT = 512L
    private const val MAXIMUM_FILE_ALIGNMENT = 64L * 1024L
    private const val IMAGE_NUMBEROF_DIRECTORY_ENTRIES = 16L
    private const val IMAGE_DIRECTORY_ENTRY_SECURITY = 4
    private const val IMAGE_FILE_MACHINE_ARM64 = 0xaa64
    private const val IMAGE_FILE_EXECUTABLE_IMAGE = 0x0002
    private const val PE32_PLUS_MAGIC = 0x020b
    private const val IMAGE_SUBSYSTEM_WINDOWS_CUI = 3
}
