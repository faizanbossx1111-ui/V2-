package com.vg.aistudio.feature.models.local

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.vg.aistudio.core.database.dao.LocalModelDao
import com.vg.aistudio.core.database.entity.LocalModelEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

sealed interface FlashProgress {
    data class Preparing(val fileName: String, val warning: String?) : FlashProgress
    data class Copying(val fileName: String, val progress: Float, val bytesCopied: Long, val totalBytes: Long) : FlashProgress
    data class Completed(val model: LocalModelEntity, val warning: String?) : FlashProgress
    data class Failed(val error: String) : FlashProgress
}

/**
 * Copies/flashes user-selected local model files (.gguf, .bin, .task, .tflite, .onnx, .zip)
 * into app-private models storage with live progress, SHA-256 verification, zip-slip protection,
 * SAF permission safety, and RAM/storage quota checks.
 * Works completely offline without Firebase.
 */
@Singleton
class LocalModelFlasher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localModelDao: LocalModelDao
) {
    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    private val supportedWeightExtensions = setOf("gguf", "bin", "task", "tflite", "onnx")

    fun flashModel(uri: Uri): Flow<FlashProgress> = flow {
        val resolver = context.contentResolver

        // Attempt to persist SAF read access gracefully (non-fatal on one-shot providers)
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        var displayName = "local_model_${System.currentTimeMillis()}.bin"
        var totalBytes = -1L

        val queryOk = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) totalBytes = cursor.getLong(sizeIdx)
                }
            }
        }.isSuccess

        if (!queryOk) {
            emit(FlashProgress.Failed("Unable to read file metadata. Grant storage/document access and retry."))
            return@flow
        }

        val format = displayName.substringAfterLast('.', "bin").uppercase()
        val freeBytes = availableStorageBytes()
        if (totalBytes > 0 && totalBytes > freeBytes) {
            val needMb = totalBytes / (1024L * 1024L)
            val freeMb = freeBytes / (1024L * 1024L)
            emit(FlashProgress.Failed("Insufficient disk space ($freeMb MB free, need at least $needMb MB). Free storage and retry."))
            return@flow
        }

        val warning = buildCompatibilityWarning(totalBytes, freeBytes)
        emit(FlashProgress.Preparing(displayName, warning))

        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val timestamp = System.currentTimeMillis()
        val destFile = File(modelsDir, "${timestamp}_$safeName")
        var extractDir: File? = null

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val buffer = ByteArray(1024 * 64)

            val stream = try {
                resolver.openInputStream(uri)
            } catch (_: SecurityException) {
                emit(FlashProgress.Failed("Permission denied reading selected document. Re-pick the file from Storage Access Framework."))
                return@flow
            }

            if (stream == null) {
                emit(FlashProgress.Failed("Unable to open selected file stream. The document provider may have removed this file."))
                return@flow
            }

            stream.use { input ->
                FileOutputStream(destFile).use { output ->
                    var read: Int
                    var lastEmitPercent = -1
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read

                        val fraction = if (totalBytes > 0) (copied.toFloat() / totalBytes).coerceIn(0f, 1f) else 0.5f
                        val percent = (fraction * 100).toInt()
                        if (percent != lastEmitPercent) {
                            lastEmitPercent = percent
                            emit(FlashProgress.Copying(displayName, fraction, copied, totalBytes))
                        }
                    }
                    output.flush()
                }
            }

            if (copied <= 0L) {
                destFile.delete()
                emit(FlashProgress.Failed("Selected file is empty (0 bytes). Choose a valid model file or .zip archive."))
                return@flow
            }

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            var finalFilePath = destFile.absolutePath
            var finalFormat = format
            var finalSize = copied
            var finalWarning = warning

            if (format == "ZIP") {
                val targetDir = File(modelsDir, "zip_${timestamp}_${safeName.substringBeforeLast('.')}")
                extractDir = targetDir
                val extractedPrimary = extractZipSafely(destFile, targetDir, freeBytes)
                if (extractedPrimary == null) {
                    targetDir.deleteRecursively()
                    destFile.delete()
                    emit(FlashProgress.Failed("ZIP archive is corrupted or contains no readable model weights (.gguf, .bin, .task, .tflite, .onnx)."))
                    return@flow
                }
                finalFilePath = extractedPrimary.absolutePath
                finalFormat = extractedPrimary.extension.uppercase().ifBlank { "ZIP" }
                finalSize = extractedPrimary.length().coerceAtLeast(copied)
                val hasManifest = File(targetDir, "manifest.json").exists() || File(targetDir, "config.json").exists()
                if (!hasManifest) {
                    val note = "Archive extracted without manifest.json/config.json — registered primary weight ${extractedPrimary.name}."
                    finalWarning = listOfNotNull(finalWarning, note).joinToString(" ")
                }
                // Remove temporary archive after successful extraction to reclaim disk space
                destFile.delete()
            }

            val quant = detectQuantization(displayName)
            val ramTier = recommendedRamTier(finalSize)

            val entity = LocalModelEntity(
                id = UUID.randomUUID().toString(),
                name = displayName.substringBeforeLast('.'),
                format = finalFormat,
                filePath = finalFilePath,
                sizeBytes = finalSize,
                quantization = quant,
                sha256Hash = sha256,
                recommendedRamTier = ramTier,
                isActive = false
            )
            localModelDao.upsertModel(entity)
            emit(FlashProgress.Completed(entity, finalWarning))
        } catch (ex: ZipSlipSecurityException) {
            extractDir?.deleteRecursively()
            if (destFile.exists()) destFile.delete()
            emit(FlashProgress.Failed("Security abort: ${ex.message}"))
        } catch (ex: Exception) {
            extractDir?.deleteRecursively()
            if (destFile.exists()) destFile.delete()
            emit(FlashProgress.Failed(ex.message ?: "Model flash failed unexpectedly."))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Safely extracts a model .zip archive with strict Zip-Slip path traversal protection
     * and cumulative uncompressed byte quota checks.
     */
    private fun extractZipSafely(zipFile: File, targetDir: File, freeBytes: Long): File? {
        if (!targetDir.exists()) targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath + File.separator
        val maxAllowedBytes = (freeBytes - 64L * 1024L * 1024L).coerceAtLeast(64L * 1024L * 1024L)
        var totalExtracted = 0L
        var entryCount = 0
        var primaryWeight: File? = null
        val buffer = ByteArray(1024 * 64)

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                val outFile = File(targetDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalTarget)) {
                    throw ZipSlipSecurityException("Unsafe path traversal entry detected in ZIP archive: ${entry.name}")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var read: Int
                        while (zis.read(buffer).also { read = it } != -1) {
                            totalExtracted += read
                            if (totalExtracted > maxAllowedBytes) {
                                throw IllegalStateException("ZIP extraction exceeded safe available storage quota.")
                            }
                            fos.write(buffer, 0, read)
                        }
                        fos.flush()
                    }
                    val ext = outFile.extension.lowercase()
                    if (ext in supportedWeightExtensions) {
                        if (primaryWeight == null || outFile.length() > (primaryWeight?.length() ?: 0L)) {
                            primaryWeight = outFile
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (entryCount == 0 || totalExtracted == 0L) return null
        return primaryWeight ?: targetDir.walkTopDown().firstOrNull { it.isFile && it.length() > 0L }
    }

    suspend fun deleteModel(model: LocalModelEntity) {
        runCatching {
            val file = File(model.filePath)
            val parent = file.parentFile
            if (parent != null && parent.name.startsWith("zip_") && parent.parentFile == modelsDir) {
                parent.deleteRecursively()
            } else if (file.exists()) {
                file.delete()
            }
        }
        localModelDao.deleteModel(model.id)
    }

    private fun availableStorageBytes(): Long = runCatching {
        val stat = StatFs(modelsDir.absolutePath)
        stat.availableBlocksLong * stat.blockSizeLong
    }.getOrDefault(Long.MAX_VALUE)

    private fun buildCompatibilityWarning(sizeBytes: Long, freeStorage: Long): String? {
        if (sizeBytes <= 0) return null
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val sizeMb = sizeBytes / (1024L * 1024L)
        val freeStorageMb = freeStorage / (1024L * 1024L)
        val totalRamMb = memInfo.totalMem / (1024L * 1024L)

        return when {
            sizeBytes > freeStorage -> "WARNING: Low storage ($freeStorageMb MB free, need $sizeMb MB)."
            sizeMb > (totalRamMb * 0.65) -> "WARNING: Model size ($sizeMb MB) may exceed safe RAM on this device ($totalRamMb MB total)."
            else -> null
        }
    }

    private fun detectQuantization(fileName: String): String {
        val upper = fileName.uppercase()
        return listOf("Q2_K", "Q3_K", "Q4_K_M", "Q4_K_S", "Q4_0", "Q5_K_M", "Q6_K", "Q8_0", "INT4", "INT8", "FP16")
            .firstOrNull { it in upper } ?: "AUTO"
    }

    private fun recommendedRamTier(sizeBytes: Long): String {
        val gb = sizeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb < 0.8 -> "3 GB+ RAM"
            gb < 2.2 -> "4–6 GB RAM"
            gb < 4.5 -> "6–8 GB RAM"
            else -> "12 GB+ RAM"
        }
    }

    private class ZipSlipSecurityException(message: String) : SecurityException(message)
}
