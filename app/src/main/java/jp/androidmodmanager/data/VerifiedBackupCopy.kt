package jp.androidmodmanager.data

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Copies a backup entry while checking its recorded size and SHA-256. */
object VerifiedBackupCopy {
    fun copyAndVerify(
        input: InputStream,
        output: OutputStream,
        expectedSize: Long,
        expectedSha256: String,
        maxBytes: Long
    ): Long {
        require(expectedSize >= 0L && maxBytes >= expectedSize) {
            "バックアップファイルのサイズが許可範囲を超えています"
        }
        require(expectedSha256.matches(Regex("[a-fA-F0-9]{64}"))) {
            "バックアップのハッシュ情報が正しくありません"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            copied += read
            require(copied <= expectedSize && copied <= maxBytes) {
                "バックアップ元ファイルのサイズが記録値または上限を超えています"
            }
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
        }
        require(copied == expectedSize) {
            "バックアップ元ファイルのサイズが記録値と一致しません"
        }
        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
        require(actualSha256.equals(expectedSha256, ignoreCase = true)) {
            "バックアップ元ファイルのSHA-256が一致しません"
        }
        return copied
    }
}