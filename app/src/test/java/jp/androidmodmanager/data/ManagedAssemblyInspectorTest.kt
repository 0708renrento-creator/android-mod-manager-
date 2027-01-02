package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedAssemblyInspectorTest {
    @Test
    fun acceptsPeOnlyWhenClrHeaderAndMetadataRootAreMapped() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0x2000,
            clrDirectorySize = 72,
            clrHeaderSize = 72,
            metadataRva = 0x2048,
            metadataSize = 16,
            metadataSignature = 0x424a5342
        ))

        assertTrue(result.isPe)
        assertEquals(true, result.managed)
        assertTrue(result.validClrHeader)
        assertEquals("x86", result.architecture)
    }

    @Test
    fun rejectsNonZeroClrRvaWithZeroDirectorySize() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0x2000,
            clrDirectorySize = 0,
            clrHeaderSize = 72,
            metadataRva = 0x2048,
            metadataSize = 16,
            metadataSignature = 0x424a5342
        ))

        assertTrue(result.isPe)
        assertEquals(null, result.managed)
        assertFalse(result.validClrHeader)
    }

    @Test
    fun rejectsClrRvaThatDoesNotMapIntoRawSection() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0x9000,
            clrDirectorySize = 72,
            clrHeaderSize = 72,
            metadataRva = 0x2048,
            metadataSize = 16,
            metadataSignature = 0x424a5342
        ))

        assertTrue(result.isPe)
        assertEquals(null, result.managed)
        assertFalse(result.validClrHeader)
    }

    @Test
    fun rejectsInvalidClrHeaderSize() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0x2000,
            clrDirectorySize = 72,
            clrHeaderSize = 0,
            metadataRva = 0x2048,
            metadataSize = 16,
            metadataSignature = 0x424a5342
        ))

        assertEquals(null, result.managed)
        assertFalse(result.validClrHeader)
    }

    @Test
    fun rejectsInvalidClrMetadataSignature() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0x2000,
            clrDirectorySize = 72,
            clrHeaderSize = 72,
            metadataRva = 0x2048,
            metadataSize = 16,
            metadataSignature = 0
        ))

        assertEquals(null, result.managed)
        assertFalse(result.validClrHeader)
    }

    @Test
    fun classifiesPeWithoutClrDirectoryAsNative() {
        val result = ManagedAssemblyInspector.inspect(buildPe(
            clrDirectoryRva = 0,
            clrDirectorySize = 0,
            clrHeaderSize = 0,
            metadataRva = 0,
            metadataSize = 0,
            metadataSignature = 0
        ))

        assertTrue(result.isPe)
        assertEquals(false, result.managed)
        assertFalse(result.validClrHeader)
    }

    private fun buildPe(
        clrDirectoryRva: Int,
        clrDirectorySize: Int,
        clrHeaderSize: Int,
        metadataRva: Int,
        metadataSize: Int,
        metadataSignature: Int
    ): ByteArray {
        val bytes = ByteArray(0x200 + 0x100)
        fun put16(offset: Int, value: Int) {
            bytes[offset] = (value and 0xff).toByte()
            bytes[offset + 1] = ((value ushr 8) and 0xff).toByte()
        }
        fun put32(offset: Int, value: Int) {
            repeat(4) { index ->
                bytes[offset + index] = ((value ushr (index * 8)) and 0xff).toByte()
            }
        }

        val peOffset = 0x80
        val optionalHeader = peOffset + 24
        put16(0, 0x5a4d)
        put32(0x3c, peOffset)
        put32(peOffset, 0x00004550)
        put16(peOffset + 4, 0x014c)
        put16(peOffset + 6, 1)
        put16(peOffset + 20, 224)
        put16(optionalHeader, 0x10b)
        put32(optionalHeader + 92, 16)
        val directory = optionalHeader + 96 + (14 * 8)
        put32(directory, clrDirectoryRva)
        put32(directory + 4, clrDirectorySize)
        val section = optionalHeader + 224
        put32(section + 8, 0x100)
        put32(section + 12, 0x2000)
        put32(section + 16, 0x100)
        put32(section + 20, 0x200)
        put32(0x200, clrHeaderSize)
        put32(0x208, metadataRva)
        put32(0x20c, metadataSize)
        put32(0x248, metadataSignature)
        return bytes
    }
}
