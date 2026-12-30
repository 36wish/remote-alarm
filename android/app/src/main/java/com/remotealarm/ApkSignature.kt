package com.remotealarm

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Reads the signing certificate of an APK straight from its APK Signature Scheme v2/v3 block, so we can
 * check a downloaded update is signed with the same key as the installed app before Android's installer
 * sees it. (Release builds are signed with v2 only; v3 is read too in case that changes.)
 */
object ApkSignature {
    private const val V2_ID = 0x7109871a
    private const val V3_ID = 0xf05368c0.toInt()
    private val MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    /** SHA-256 (lower-case hex) of the first signer's certificate, or null if the APK has no v2/v3 signature. */
    fun certificateSha256(apk: File): String? = runCatching {
        RandomAccessFile(apk, "r").use { f ->
            val len = f.length()
            // End of central directory: search the last 64 KB + 22 bytes for its signature.
            val tailSize = minOf(len, 65_557L).toInt()
            val tail = ByteArray(tailSize)
            f.seek(len - tailSize)
            f.readFully(tail)
            var eocd = -1
            for (i in tailSize - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() && tail[i + 2] == 5.toByte() && tail[i + 3] == 6.toByte()) {
                    eocd = i; break
                }
            }
            if (eocd < 0) return null
            val cdOffset = ByteBuffer.wrap(tail, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            if (cdOffset < 32) return null
            val footer = ByteArray(24)
            f.seek(cdOffset - 24)
            f.readFully(footer)
            if (!footer.copyOfRange(8, 24).contentEquals(MAGIC)) return null
            val blockSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (blockSize < 24 || blockSize > cdOffset || blockSize > 20_000_000) return null
            val pairs = ByteArray((blockSize - 24).toInt())
            f.seek(cdOffset - blockSize)
            f.readFully(pairs)
            certificateFromPairs(ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN))
        }
    }.getOrNull()

    /** Walks the ID-value pairs of a signing block (without its size fields and magic). */
    internal fun certificateFromPairs(buf: ByteBuffer): String? {
        var found: ByteArray? = null
        var foundIsV3 = false
        while (buf.remaining() >= 12) {
            val pairLen = buf.long
            if (pairLen < 4 || pairLen > buf.remaining()) return null
            val id = buf.int
            val value = ByteArray((pairLen - 4).toInt())
            buf.get(value)
            if (id == V2_ID || id == V3_ID) {
                val cert = firstCertificate(ByteBuffer.wrap(value).order(ByteOrder.LITTLE_ENDIAN))
                if (cert != null && (found == null || (id == V3_ID && !foundIsV3))) {
                    found = cert
                    foundIsV3 = id == V3_ID
                }
            }
        }
        return found?.let { sha256(it) }
    }

    private fun lengthPrefixed(buf: ByteBuffer): ByteBuffer {
        val n = buf.int
        require(n >= 0 && n <= buf.remaining())
        val slice = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
        slice.limit(n)
        buf.position(buf.position() + n)
        return slice
    }

    /** signers → signer → signed data → (digests, certificates) → first certificate. */
    private fun firstCertificate(value: ByteBuffer): ByteArray? = runCatching {
        val signers = lengthPrefixed(value)
        val signer = lengthPrefixed(signers)
        val signedData = lengthPrefixed(signer)
        lengthPrefixed(signedData) // digests
        val certificates = lengthPrefixed(signedData)
        val cert = lengthPrefixed(certificates)
        ByteArray(cert.remaining()).also { cert.get(it) }
    }.getOrNull()

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
