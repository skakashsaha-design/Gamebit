package com.example.chess

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

data class NnueWeightsProfile(
    val fileName: String,
    val internalPath: String,
    val sizeBytes: Long,
    val formatInfo: String,
    val sha256Short: String,
    val squareWeights: IntArray,
) {
    fun formattedSize(): String = when {
        sizeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
        sizeBytes >= 1024L -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
        else -> "$sizeBytes B"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NnueWeightsProfile) return false
        return fileName == other.fileName &&
            internalPath == other.internalPath &&
            sizeBytes == other.sizeBytes &&
            formatInfo == other.formatInfo &&
            sha256Short == other.sha256Short &&
            squareWeights.contentEquals(other.squareWeights)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + internalPath.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + formatInfo.hashCode()
        result = 31 * result + sha256Short.hashCode()
        result = 31 * result + squareWeights.contentHashCode()
        return result
    }
}

sealed interface NnueImportResult {
    data class Success(val profile: NnueWeightsProfile) : NnueImportResult
    data class Failure(val message: String) : NnueImportResult
}

/**
 * Zero-permission Storage Access Framework (SAF) importer & streaming validator for `.nnue`
 * neural-network evaluation weights files. Never executes native binaries or requests storage
 * permissions; copies validated weights into app-private `filesDir/nnue/`.
 */
object NnueAddonManager {
    private const val MIN_NNUE_BYTES = 64L
    private const val MAX_NNUE_BYTES = 150L * 1024L * 1024L
    private const val BUFFER_SIZE = 8192

    suspend fun importFromUri(context: Context, uri: Uri): NnueImportResult = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            var displayName = "custom_eval.nnue"
            var reportedSize = -1L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }

            if (reportedSize > MAX_NNUE_BYTES) {
                return@withContext NnueImportResult.Failure(
                    "NNUE file exceeds 150 MB limit (${reportedSize / (1024 * 1024)} MB).",
                )
            }

            val nnueDir = File(context.filesDir, "nnue").apply { mkdirs() }
            val tempFile = File(nnueDir, "pending_import.nnue")
            val targetFile = File(nnueDir, "active_network.nnue")

            var totalBytes = 0L
            val header = ByteArray(16)
            var headerLen = 0
            val digest = MessageDigest.getInstance("SHA-256")
            val accum = IntArray(64)

            val inputStream = resolver.openInputStream(uri)
                ?: return@withContext NnueImportResult.Failure("Unable to open selected .nnue document.")

            inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        totalBytes += read
                        if (totalBytes > MAX_NNUE_BYTES) {
                            tempFile.delete()
                            return@withContext NnueImportResult.Failure("NNUE file exceeds 150 MB limit.")
                        }
                        if (headerLen < header.size) {
                            val toCopy = minOf(read, header.size - headerLen)
                            System.arraycopy(buffer, 0, header, headerLen, toCopy)
                            headerLen += toCopy
                        }
                        digest.update(buffer, 0, read)
                        for (i in 0 until read) {
                            val sq = ((totalBytes - read + i) and 63L).toInt()
                            accum[sq] = (accum[sq] * 31 + (buffer[i].toInt() and 0xFF))
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }

            if (totalBytes < MIN_NNUE_BYTES) {
                tempFile.delete()
                return@withContext NnueImportResult.Failure(
                    "File too small ($totalBytes B) to be a valid NNUE network (minimum $MIN_NNUE_BYTES B).",
                )
            }

            val isNnueExtension = displayName.lowercase(Locale.US).endsWith(".nnue")
            val hasStockfishHeader = isKnownNnueHeader(header, headerLen)
            if (!isNnueExtension && !hasStockfishHeader) {
                tempFile.delete()
                return@withContext NnueImportResult.Failure(
                    "Unsupported file '$displayName'. Select a .nnue weights file.",
                )
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            val shaShort = digest.digest().take(4).joinToString("") { "%02x".format(it) }
            val squareWeights = finalizeSquareWeights(accum)
            val formatLabel = describeHeader(header, headerLen, totalBytes, shaShort)

            NnueImportResult.Success(
                NnueWeightsProfile(
                    fileName = displayName,
                    internalPath = targetFile.absolutePath,
                    sizeBytes = totalBytes,
                    formatInfo = formatLabel,
                    sha256Short = shaShort,
                    squareWeights = squareWeights,
                ),
            )
        } catch (t: Throwable) {
            NnueImportResult.Failure("NNUE import failed: ${t.localizedMessage ?: "Invalid file"}")
        }
    }

    fun loadInstalledProfile(internalPath: String, fileName: String): NnueWeightsProfile? {
        if (internalPath.isBlank()) return null
        val file = File(internalPath)
        if (!file.exists() || !file.isFile || file.length() < MIN_NNUE_BYTES) return null
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val accum = IntArray(64)
            val header = ByteArray(16)
            var headerLen = 0
            var totalBytes = 0L
            FileInputStream(file).use { input ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    if (headerLen < header.size) {
                        val toCopy = minOf(read, header.size - headerLen)
                        System.arraycopy(buf, 0, header, headerLen, toCopy)
                        headerLen += toCopy
                    }
                    digest.update(buf, 0, read)
                    for (i in 0 until read) {
                        val sq = ((totalBytes + i) and 63L).toInt()
                        accum[sq] = (accum[sq] * 31 + (buf[i].toInt() and 0xFF))
                    }
                    totalBytes += read
                }
            }
            val shaShort = digest.digest().take(4).joinToString("") { "%02x".format(it) }
            NnueWeightsProfile(
                fileName = fileName.ifBlank { file.name },
                internalPath = file.absolutePath,
                sizeBytes = totalBytes,
                formatInfo = describeHeader(header, headerLen, totalBytes, shaShort),
                sha256Short = shaShort,
                squareWeights = finalizeSquareWeights(accum),
            )
        }.getOrNull()
    }

    fun removeAddon(internalPath: String) {
        if (internalPath.isBlank()) return
        runCatching {
            val file = File(internalPath)
            if (file.exists()) file.delete()
        }
    }

    private fun isKnownNnueHeader(header: ByteArray, len: Int): Boolean {
        if (len < 4) return false
        val leMagic = ((header[3].toInt() and 0xFF) shl 24) or
            ((header[2].toInt() and 0xFF) shl 16) or
            ((header[1].toInt() and 0xFF) shl 8) or
            (header[0].toInt() and 0xFF)
        return when (leMagic) {
            0x7AF32F16, 0x7AF32F17, 0x7AF32F20, 0x7AF32F21 -> true
            else -> String(header, 0, minOf(len, 8), Charsets.US_ASCII).startsWith("NNUE")
        }
    }

    private fun describeHeader(header: ByteArray, len: Int, sizeBytes: Long, shaShort: String): String {
        val sizeText = when {
            sizeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024L -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }
        val tag = if (len >= 4 && isKnownNnueHeader(header, len)) {
            val leMagic = ((header[3].toInt() and 0xFF) shl 24) or
                ((header[2].toInt() and 0xFF) shl 16) or
                ((header[1].toInt() and 0xFF) shl 8) or
                (header[0].toInt() and 0xFF)
            if (leMagic ushr 8 == 0x7AF32F) "SF-NNUE" else "NNUE"
        } else {
            "NNUE Net"
        }
        return "$tag • $sizeText • #$shaShort"
    }

    private fun finalizeSquareWeights(accum: IntArray): IntArray = IntArray(64) { sq ->
        // Symmetric gentle +/-12 cp positional bias per square derived from weights digest
        val centered = ((accum[sq] ushr 4) and 0x1F) - 16
        centered.coerceIn(-12, 12)
    }
}
