package com.example.data.local

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

data class StorageBreakdown(
    val totalBuddiesBytes: Long = 0L,
    val imagesBytes: Long = 0L,
    val videosBytes: Long = 0L,
    val documentsBytes: Long = 0L,
    val audioBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val availablePhoneBytes: Long = 0L,
    val totalPhoneBytes: Long = 0L
)

data class InspectedFile(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String
)

class LocalStorageManager(
    private val context: Context,
    private val localMediaDao: LocalMediaDao
) {
    private val mediaRoot: File
        get() = File(context.filesDir, "buddies_media").apply { mkdirs() }

    private val cacheRoot: File
        get() = File(context.cacheDir, "buddies_cache").apply { mkdirs() }

    private val stagingRoot: File
        get() = File(context.cacheDir, "buddies_upload_staging").apply { mkdirs() }

    fun categoryDir(category: String): File {
        val sub = when (category.uppercase()) {
            "IMAGE" -> "images"
            "VIDEO" -> "videos"
            "DOCUMENT" -> "documents"
            "AUDIO", "VOICE" -> "audio"
            else -> "other"
        }
        return File(mediaRoot, sub).apply { mkdirs() }
    }

    fun createStagingFile(attachmentId: String, fileName: String): File {
        val safeName = sanitizeFileName(fileName)
        return File(stagingRoot, "${attachmentId}_$safeName")
    }

    fun sanitizeFileName(rawName: String): String {
        val cleaned = rawName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._\\-]"), "_")
            .trim('_', '.')
        return cleaned.ifBlank { "attachment_${System.currentTimeMillis()}" }.take(120)
    }

    fun availableInternalBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.availableBytes
    }

    fun totalInternalBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.totalBytes
    }

    fun resolveMimeType(uri: Uri, fileName: String): String {
        val fromResolver = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        if (!fromResolver.isNullOrBlank() && fromResolver != "application/octet-stream") {
            return fromResolver
        }
        return inferMimeTypeFromFileName(fileName)
    }

    /**
     * Queries display name and size safely, then performs a single-pass streaming copy of the
     * selected content:// or file:// URI into [stagingFile] while computing SHA-256 and enforcing
     * both [maxAllowedBytes] and available device storage. Deletes partial [stagingFile] on error.
     */
    suspend fun stageAndInspectUriStreaming(
        uri: Uri,
        maxAllowedBytes: Long,
        stagingFileProvider: (fileName: String) -> File
    ): Pair<InspectedFile, File> = withContext(Dispatchers.IO) {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "content" && scheme != "file") {
            throw IllegalArgumentException("Unsupported file location scheme: ${scheme.ifBlank { "unknown" }}")
        }

        val cr = context.contentResolver
        var displayName = uri.lastPathSegment?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "attachment_${System.currentTimeMillis()}"
        var reportedSize = -1L

        if (scheme == "content") {
            try {
                cr.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            reportedSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: SecurityException) {
                throw SecurityException("Permission to read the selected file expired. Please choose the file again.")
            }
        } else {
            val file = uri.path?.let { File(it) }
            if (file == null || !file.exists() || !file.canRead()) {
                throw IllegalStateException("Selected file does not exist or cannot be read.")
            }
            displayName = file.name.ifBlank { displayName }
            reportedSize = file.length()
        }

        val mime = resolveMimeType(uri, displayName)
        val safeMax = maxAllowedBytes.coerceAtLeast(1_048_576L)
        if (reportedSize > safeMax) {
            val maxMb = safeMax / (1024L * 1024L)
            throw IllegalArgumentException("File exceeds the group limit of $maxMb MB set by the Owner.")
        }

        val minReserveBytes = 50L * 1024L * 1024L
        val avail = availableInternalBytes()
        if (reportedSize > 0L && avail < reportedSize + minReserveBytes) {
            throw IllegalStateException("Insufficient phone storage to prepare this transfer.")
        } else if (avail < minReserveBytes) {
            throw IllegalStateException("Insufficient phone storage to prepare this transfer.")
        }

        val stagingFile = stagingFileProvider(displayName)
        stagingFile.parentFile?.mkdirs()

        val digest = MessageDigest.getInstance("SHA-256")
        var counted = 0L
        try {
            val inputStream = cr.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open the selected file. It may have been moved or permission expired.")
            inputStream.use { input ->
                FileOutputStream(stagingFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        counted += read
                        if (counted > safeMax) {
                            val maxMb = safeMax / (1024L * 1024L)
                            throw IllegalArgumentException("File exceeds the group limit of $maxMb MB set by the Owner.")
                        }
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                    }
                    output.flush()
                }
            }
        } catch (e: Exception) {
            safeDeleteStagingFile(stagingFile)
            throw e
        }

        if (counted <= 0L) {
            safeDeleteStagingFile(stagingFile)
            throw IllegalStateException("The selected file is empty or unreadable.")
        }

        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        InspectedFile(
            fileName = displayName,
            mimeType = mime,
            sizeBytes = counted,
            sha256 = sha256
        ) to stagingFile
    }

    suspend fun inspectUriStreaming(uri: Uri): InspectedFile = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "attachment_${System.currentTimeMillis()}"
        var size = -1L
        if (uri.scheme.equals("content", ignoreCase = true)) {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val mime = resolveMimeType(uri, name)
        val digest = MessageDigest.getInstance("SHA-256")
        var counted = 0L
        cr.openInputStream(uri)?.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
                counted += read
            }
        } ?: throw IllegalStateException("Cannot open selected file")

        val finalSize = if (size > 0L) size else counted
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        InspectedFile(fileName = name, mimeType = mime, sizeBytes = finalSize, sha256 = sha256)
    }

    suspend fun moveToPermanentMedia(
        stagingFile: File,
        attachmentId: String,
        category: String,
        fileName: String
    ): File = withContext(Dispatchers.IO) {
        val target = targetLocalFile(attachmentId, category, fileName)
        if (stagingFile.canonicalPath == target.canonicalPath) return@withContext target
        if (stagingFile.renameTo(target)) return@withContext target
        // Cross-directory or cross-mount fallback copy
        FileInputStream(stagingFile).use { input ->
            FileOutputStream(target).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        }
        safeDeleteStagingFile(stagingFile)
        target
    }

    suspend fun exportFileToUri(sourceFile: File, destinationUri: Uri): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (!sourceFile.exists() || !sourceFile.canRead()) {
                return@withContext Result.failure(IllegalStateException("Local file is not available to export."))
            }
            val outputStream = context.contentResolver.openOutputStream(destinationUri)
                ?: return@withContext Result.failure(IllegalStateException("Could not open destination location for saving."))
            outputStream.use { output ->
                FileInputStream(sourceFile).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                    }
                    output.flush()
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun safeDeleteStagingFile(file: File): Boolean = try {
        val rootPath = stagingRoot.canonicalPath + File.separator
        if (file.exists() && file.canonicalPath.startsWith(rootPath)) {
            file.delete()
        } else {
            false
        }
    } catch (_: Exception) {
        false
    }

    fun deleteStagingFilesForAttachment(attachmentId: String) {
        try {
            val prefix = "${attachmentId}_"
            stagingRoot.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach {
                safeDeleteStagingFile(it)
            }
        } catch (_: Exception) { }
    }

    suspend fun computeStorageBreakdown(): StorageBreakdown = withContext(Dispatchers.IO) {
        val images = dirSize(categoryDir("IMAGE"))
        val videos = dirSize(categoryDir("VIDEO"))
        val docs = dirSize(categoryDir("DOCUMENT"))
        val audio = dirSize(categoryDir("AUDIO"))
        val other = dirSize(categoryDir("OTHER"))
        val cache = dirSize(cacheRoot) + dirSize(stagingRoot) + dirSize(File(context.cacheDir, "image_cache"))
        StorageBreakdown(
            totalBuddiesBytes = images + videos + docs + audio + other + cache,
            imagesBytes = images,
            videosBytes = videos,
            documentsBytes = docs,
            audioBytes = audio,
            cacheBytes = cache,
            availablePhoneBytes = availableInternalBytes(),
            totalPhoneBytes = totalInternalBytes()
        )
    }

    suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        val before = dirSize(cacheRoot) + dirSize(File(context.cacheDir, "image_cache"))
        cacheRoot.deleteRecursively()
        cacheRoot.mkdirs()
        File(context.cacheDir, "image_cache").deleteRecursively()
        before
    }

    suspend fun cleanExpiredCache(maxAgeDays: Int): Long = withContext(Dispatchers.IO) {
        if (maxAgeDays <= 0) return@withContext 0L
        val cutoff = System.currentTimeMillis() - maxAgeDays * 24L * 60L * 60L * 1000L
        var freed = 0L
        cacheRoot.walkTopDown().filter { it.isFile && it.lastModified() < cutoff }.forEach { file ->
            freed += file.length()
            file.delete()
        }
        stagingRoot.walkTopDown().filter { it.isFile && it.lastModified() < cutoff }.forEach { file ->
            freed += file.length()
            file.delete()
        }
        freed
    }

    suspend fun deleteLocalMediaItem(item: LocalMediaEntity) = withContext(Dispatchers.IO) {
        val file = File(item.localPath)
        // Strict confinement: only delete inside app-owned mediaRoot
        if (file.canonicalPath.startsWith(mediaRoot.canonicalPath + File.separator)) {
            file.delete()
        }
        localMediaDao.deleteById(item.attachmentId)
    }

    suspend fun deleteLocalMediaByCategory(category: String) = withContext(Dispatchers.IO) {
        categoryDir(category).deleteRecursively()
        categoryDir(category).mkdirs()
        localMediaDao.deleteByCategory(category)
    }

    suspend fun deleteAllLocalMedia() = withContext(Dispatchers.IO) {
        mediaRoot.deleteRecursively()
        mediaRoot.mkdirs()
        localMediaDao.clearAll()
    }

    fun targetLocalFile(attachmentId: String, category: String, fileName: String): File {
        val safeName = sanitizeFileName(fileName)
        return File(categoryDir(category), "${attachmentId}_$safeName")
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        fun inferMimeTypeFromFileName(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext.isBlank()) return "application/octet-stream"
            val explicit = when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "heic", "heif" -> "image/heic"
                "mp4" -> "video/mp4"
                "mov" -> "video/quicktime"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "wav" -> "audio/wav"
                "ogg", "opus" -> "audio/ogg"
                "pdf" -> "application/pdf"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "txt" -> "text/plain"
                "csv" -> "text/csv"
                "json" -> "application/json"
                "zip" -> "application/zip"
                "7z" -> "application/x-7z-compressed"
                "rar" -> "application/vnd.rar"
                else -> null
            }
            if (explicit != null) return explicit
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }
}
