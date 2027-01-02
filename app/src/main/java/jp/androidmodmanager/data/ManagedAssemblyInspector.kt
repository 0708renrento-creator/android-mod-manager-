package jp.androidmodmanager.data

data class PeAssemblyInspection(
    val isPe: Boolean,
    val architecture: String?,
    val managed: Boolean?
)

/** Reads the PE/CLR headers only. It never loads or executes the inspected assembly. */
object ManagedAssemblyInspector {
    fun inspect(bytes: ByteArray): PeAssemblyInspection {
        fun u16(offset: Int): Int? {
            if (offset < 0 || offset + 2 > bytes.size) return null
            return (bytes[offset].toInt() and 0xff) or
                ((bytes[offset + 1].toInt() and 0xff) shl 8)
        }

        fun u32(offset: Int): Long? {
            if (offset < 0 || offset + 4 > bytes.size) return null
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
        if (directoryCount <= 14) return PeAssemblyInspection(true, architectureFor(machine), false)
        val clrRva = u32(optional + directoryOffset + (14 * 8))
            ?: return PeAssemblyInspection(true, architectureFor(machine), null)
        return PeAssemblyInspection(true, architectureFor(machine), clrRva != 0L)
    }

    private fun architectureFor(machine: Int): String? = when (machine) {
        0x014c -> "x86"
        0x8664 -> "x86_64"
        0xaa64 -> "ARM64"
        0x01c0, 0x01c4 -> "ARM"
        else -> "Unknown PE machine (0x${machine.toString(16)})"
    }
}
