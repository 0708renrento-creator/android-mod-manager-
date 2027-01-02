package jp.androidmodmanager.data

data class PeAssemblyInspection(
    val isPe: Boolean,
    val architecture: String?,
    val managed: Boolean?,
    val validClrHeader: Boolean = false
)

/** Reads the PE/CLR headers only. It never loads or executes the inspected assembly. */
object ManagedAssemblyInspector {
    fun inspect(bytes: ByteArray): PeAssemblyInspection {
        fun u16(offset: Int): Int? {
            if (offset < 0 || offset.toLong() + 2L > bytes.size) return null
            return (bytes[offset].toInt() and 0xff) or
                ((bytes[offset + 1].toInt() and 0xff) shl 8)
        }

        fun u32(offset: Int): Long? {
            if (offset < 0 || offset.toLong() + 4L > bytes.size) return null
            return (bytes[offset].toLong() and 0xff) or
                ((bytes[offset + 1].toLong() and 0xff) shl 8) or
                ((bytes[offset + 2].toLong() and 0xff) shl 16) or
                ((bytes[offset + 3].toLong() and 0xff) shl 24)
        }

        if (u16(0) != 0x5A4D) return PeAssemblyInspection(false, null, null)
        val peOffsetLong = u32(0x3c) ?: return PeAssemblyInspection(false, null, null)
        if (peOffsetLong > Int.MAX_VALUE) return PeAssemblyInspection(false, null, null)
        val peOffset = peOffsetLong.toInt()
        if (u32(peOffset) != 0x00004550L) return PeAssemblyInspection(false, null, null)

        val machine = u16(peOffset + 4) ?: return PeAssemblyInspection(true, null, null)
        val sectionCount = u16(peOffset + 6) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val optionalSize = u16(peOffset + 20) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val optional = peOffset + 24
        val magic = u16(optional) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val directoryOffset = when (magic) {
            0x10b -> 96
            0x20b -> 112
            else -> return PeAssemblyInspection(true, architectureFor(machine), null)
        }
        if (optionalSize < directoryOffset + (15 * 8)) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }
        val directoryCountOffset = if (magic == 0x10b) 92 else 108
        val directoryCount = u32(optional + directoryCountOffset)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        if (directoryCount <= 14) {
            return PeAssemblyInspection(true, architectureFor(machine), false)
        }

        val clrDirectory = optional + directoryOffset + (14 * 8)
        val clrRva = u32(clrDirectory)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val clrSize = u32(clrDirectory + 4)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        if (clrRva == 0L && clrSize == 0L) {
            return PeAssemblyInspection(true, architectureFor(machine), false)
        }
        if (clrRva == 0L || clrSize < MIN_CLR_HEADER_SIZE || sectionCount !in 1..MAX_PE_SECTIONS) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }

        val sectionTable = optional.toLong() + optionalSize
        val sectionTableEnd = sectionTable + sectionCount.toLong() * PE_SECTION_HEADER_SIZE
        if (sectionTable < 0L || sectionTableEnd > bytes.size.toLong()) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }

        data class Section(
            val virtualAddress: Long,
            val virtualSize: Long,
            val rawPointer: Long,
            val rawSize: Long
        )

        val sections = ArrayList<Section>(sectionCount)
        repeat(sectionCount) { index ->
            val offset = sectionTable.toInt() + index * PE_SECTION_HEADER_SIZE
            val virtualSize = u32(offset + 8) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
            val virtualAddress = u32(offset + 12) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
            val rawSize = u32(offset + 16) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
            val rawPointer = u32(offset + 20) ?: return PeAssemblyInspection(true, architectureFor(machine), null)
            sections += Section(virtualAddress, virtualSize, rawPointer, rawSize)
        }

        fun rvaToOffset(rva: Long, requiredBytes: Long): Int? {
            for (section in sections) {
                if (rva < section.virtualAddress) continue
                val delta = rva - section.virtualAddress
                if (delta >= section.rawSize || requiredBytes > section.rawSize - delta) continue
                val fileOffset = section.rawPointer + delta
                if (fileOffset < 0L || fileOffset + requiredBytes > bytes.size.toLong()) continue
                if (section.virtualSize > 0L && delta >= section.virtualSize) continue
                return fileOffset.toInt()
            }
            return null
        }

        val cliOffset = rvaToOffset(clrRva, MIN_CLR_HEADER_SIZE)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val clrHeaderSize = u32(cliOffset)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        if (clrHeaderSize < MIN_CLR_HEADER_SIZE || clrHeaderSize > clrSize) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }

        val metadataRva = u32(cliOffset + CLR_METADATA_DIRECTORY_OFFSET)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        val metadataSize = u32(cliOffset + CLR_METADATA_DIRECTORY_OFFSET + 4)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        if (metadataRva == 0L || metadataSize < METADATA_ROOT_MIN_SIZE) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }
        val metadataOffset = rvaToOffset(metadataRva, 4L)
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        if (u32(metadataOffset) != METADATA_SIGNATURE) {
            return PeAssemblyInspection(true, architectureFor(machine), null)
        }

        return PeAssemblyInspection(
            isPe = true,
            architecture = architectureFor(machine),
            managed = true,
            validClrHeader = true
        )
    }
    private const val PE_SECTION_HEADER_SIZE = 40
    private const val MAX_PE_SECTIONS = 96
    private const val MIN_CLR_HEADER_SIZE = 72L
    private const val CLR_METADATA_DIRECTORY_OFFSET = 8
    private const val METADATA_ROOT_MIN_SIZE = 16L
    private const val METADATA_SIGNATURE = 0x424a5342L

    private fun architectureFor(machine: Int): String? = when (machine) {
        0x014c -> "x86"
        0x8664 -> "x86_64"
        0xaa64 -> "ARM64"
        0x01c0, 0x01c4 -> "ARM"
        else -> "Unknown PE machine (0x${machine.toString(16)})"
    }
}
