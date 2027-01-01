package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class VerifiedBackupCopyTest {
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun copiesOnlyWhenSizeAndHashMatch() {
        val bytes = "manager backup test".toByteArray()
        val output = ByteArrayOutputStream()
        val copied = VerifiedBackupCopy.copyAndVerify(
            input = ByteArrayInputStream(bytes),
            output = output,
            expectedSize = bytes.size.toLong(),
            expectedSha256 = sha256(bytes),
            maxBytes = 100
        )
        assertEquals(bytes.size.toLong(), copied)
        assertEquals(bytes.toList(), output.toByteArray().toList())
    }

    @Test
    fun rejectsUnexpectedSizeHashAndLimit() {
        val bytes = "manager backup test".toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedBackupCopy.copyAndVerify(
                ByteArrayInputStream(bytes), ByteArrayOutputStream(),
                bytes.size.toLong() + 1, sha256(bytes), 100
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedBackupCopy.copyAndVerify(
                ByteArrayInputStream(bytes), ByteArrayOutputStream(),
                bytes.size.toLong(), "0".repeat(64), 100
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedBackupCopy.copyAndVerify(
                ByteArrayInputStream(bytes), ByteArrayOutputStream(),
                bytes.size.toLong(), sha256(bytes), bytes.size.toLong() - 1
            )
        }
    }
}
