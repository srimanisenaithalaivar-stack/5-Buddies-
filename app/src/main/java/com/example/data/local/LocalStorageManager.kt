package com.example.data.local

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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

    fun availableInternalBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.availableBytes
    }

    fun totalInternalBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.totalBytes
    }

    suspend fun inspectUriStreaming(uri: Uri): InspectedFile = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val mime = cr.getType(uri) ?: "application/octet-stream"
        var name = "attachment_${System.currentTimeMillis()}"
        var size = 0L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }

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

    suspend fun computeStorageBreakdown(): StorageBreakdown = withContext(Dispatchers.IO) {
        val images = dirSize(categoryDir("IMAGE"))
        val videos = dirSize(categoryDir("VIDEO"))
        val docs = dirSize(categoryDir("DOCUMENT"))
        val audio = dirSize(categoryDir("AUDIO"))
        val other = dirSize(categoryDir("OTHER"))
        val cache = dirSize(cacheRoot) + dirSize(File(context.cacheDir, "image_cache"))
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
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._\\-]"), "_")
        return File(categoryDir(category), "${attachmentId}_$safeName")
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
