package com.kakaomediabackup.integrity

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * 원본 파일을 일절 재인코딩·변형하지 않고 스트리밍 방식으로 SHA-256 해시를 계산하는 유틸리티.
 * 대용량 동영상(수백 MB ~ 수 GB)도 메모리 부족(OOM) 없이 64KB 버퍼로 안전하게 처리한다.
 */
object Sha256Hasher {

    private const val BUFFER_SIZE = 64 * 1024

    data class CopyHashResult(
        val bytesCopied: Long,
        val sha256Hex: String
    )

    /**
     * 입력 스트림을 출력 스트림으로 바이트 단위 그대로 복사하면서 동시에 SHA-256 해시를 계산한다.
     */
    fun copyAndHash(input: InputStream, output: OutputStream): CopyHashResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var totalBytes = 0L

        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            totalBytes += read
        }
        output.flush()
        return CopyHashResult(
            bytesCopied = totalBytes,
            sha256Hex = digest.digest().toHexLower()
        )
    }

    /**
     * 파일의 SHA-256 해시를 스트리밍으로 계산한다.
     */
    fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        file.inputStream().buffered(BUFFER_SIZE).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexLower()
    }

    /**
     * 바이트 배열의 SHA-256 해시를 계산한다 (단위 테스트 및 URI 식별자 해싱용).
     */
    fun hashBytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(bytes).toHexLower()
    }

    fun hashString(text: String): String = hashBytes(text.toByteArray(Charsets.UTF_8))

    private fun ByteArray.toHexLower(): String {
        val hexChars = "0123456789abcdef"
        val result = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            result[i * 2] = hexChars[v ushr 4]
            result[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(result)
    }
}
