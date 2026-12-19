package com.example.data.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.R
import com.example.data.local.LocalMediaEntity
import com.example.di.AppContainerProvider
import com.example.model.BuddiesConstants
import com.example.model.UploadStatus
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.io.File

class LargeMediaUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_ATTACHMENT_ID = "attachment_id"
        const val KEY_LOCAL_PATH = "local_path"
        const val KEY_STORAGE_PATH = "storage_path"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_MIME_TYPE = "mime_type"
        const val KEY_SIZE_BYTES = "size_bytes"
        const val KEY_SHA256 = "sha256"
        const val KEY_MESSAGE_TYPE = "message_type"
        const val KEY_CAPTION = "caption"
        const val KEY_SENDER_NAME = "sender_name"
        const val KEY_SENDER_PHOTO = "sender_photo"
        const val KEY_DURATION_MS = "duration_ms"
        const val KEY_EPOCH = "epoch"
        const val KEY_CLEANUP_TEMP = "cleanup_temp"
        const val KEY_MEMBER_UIDS = "member_uids"
        private const val CHANNEL_ID = "buddies_transfers"
        private const val TAG = "LargeMediaUploadWorker"
    }

    override suspend fun doWork(): Result {
        val attachmentId = inputData.getString(KEY_ATTACHMENT_ID) ?: return Result.failure()
        val localPath = inputData.getString(KEY_LOCAL_PATH) ?: return Result.failure()
        val storagePath = inputData.getString(KEY_STORAGE_PATH) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: "Attachment"
        val mimeType = inputData.getString(KEY_MIME_TYPE) ?: "application/octet-stream"
        val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, 0L)
        val sha256 = inputData.getString(KEY_SHA256) ?: ""
        val messageType = inputData.getString(KEY_MESSAGE_TYPE) ?: "DOCUMENT"
        val caption = inputData.getString(KEY_CAPTION) ?: ""
        val senderName = inputData.getString(KEY_SENDER_NAME) ?: "Buddy"
        val senderPhoto = inputData.getString(KEY_SENDER_PHOTO) ?: ""
        val durationMs = inputData.getLong(KEY_DURATION_MS, 0L)
        val epoch = inputData.getLong(KEY_EPOCH, 1L)
        val cleanupTemp = inputData.getBoolean(KEY_CLEANUP_TEMP, true)
        val memberUids = inputData.getStringArray(KEY_MEMBER_UIDS)?.toList().orEmpty()

        val container = AppContainerProvider.get(applicationContext)
        val db = container.firestore
        val storage = container.storage
        val uid = container.auth.currentUser?.uid ?: run {
            markFailed(
                db = db,
                attachmentId = attachmentId,
                reason = "You are not signed in. Please sign in and try again.",
                fileName = fileName,
                sizeBytes = sizeBytes,
                localFile = File(localPath),
                cleanupTemp = cleanupTemp,
                container = container
            )
            return Result.failure()
        }

        val localFile = File(localPath)
        if (!localFile.exists() || !localFile.canRead()) {
            markFailed(
                db = db,
                attachmentId = attachmentId,
                reason = "Staged file is missing or unreadable. Please select the file and try again.",
                fileName = fileName,
                sizeBytes = sizeBytes,
                localFile = localFile,
                cleanupTemp = cleanupTemp,
                container = container
            )
            return Result.failure()
        }

        try {
            setForeground(createForegroundInfo(attachmentId.hashCode(), fileName, 0))
        } catch (_: Exception) { }

        val prefs = applicationContext.getSharedPreferences("buddies_upload_sessions", Context.MODE_PRIVATE)
        val metadata = StorageMetadata.Builder()
            .setContentType(mimeType)
            .setCustomMetadata("sha256", sha256)
            .setCustomMetadata("groupId", BuddiesConstants.GROUP_ID)
            .build()

        val ref = storage.reference.child(storagePath)

        return try {
            val savedSessionStr = prefs.getString(attachmentId, null)
            val resumeUri = savedSessionStr?.let { Uri.parse(it) }

            suspend fun runUpload(sessionUriToResume: Uri?) {
                val uploadTask = if (sessionUriToResume != null) {
                    ref.putFile(Uri.fromFile(localFile), metadata, sessionUriToResume)
                } else {
                    ref.putFile(Uri.fromFile(localFile), metadata)
                }
                uploadTask.addOnProgressListener { snap ->
                    val newSessionUri = snap.uploadSessionUri
                    if (newSessionUri != null) {
                        prefs.edit().putString(attachmentId, newSessionUri.toString()).apply()
                    }
                    val total = snap.totalByteCount.coerceAtLeast(sizeBytes).coerceAtLeast(1L)
                    val pct = ((snap.bytesTransferred * 100L) / total).toInt().coerceIn(0, 100)
                    container.mediaTransferRepository.updateTransferProgress(
                        ActiveTransferState(
                            id = attachmentId,
                            fileName = fileName,
                            isUpload = true,
                            progressPercent = pct,
                            bytesTransferred = snap.bytesTransferred,
                            totalBytes = total,
                            status = "RUNNING"
                        )
                    )
                }
                uploadTask.await()
            }

            try {
                runUpload(resumeUri)
            } catch (e: StorageException) {
                // If an old resumable upload session expired on the server, clear it and try once fresh.
                if (resumeUri != null && e.errorCode == StorageException.ERROR_OBJECT_NOT_FOUND) {
                    Log.w(TAG, "Stale upload session expired for $attachmentId; restarting fresh upload")
                    prefs.edit().remove(attachmentId).apply()
                    runUpload(null)
                } else {
                    throw e
                }
            }

            prefs.edit().remove(attachmentId).apply()

            val downloadUrl = ref.downloadUrl.await().toString()
            db.collection("attachments").document(attachmentId).update(
                mapOf(
                    "uploadStatus" to UploadStatus.COMPLETED.name,
                    "downloadUrl" to downloadUrl,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            // Create the encrypted message pointing to this completed attachment
            val textToEncrypt = caption.ifBlank { fileName }
            val ciphertext = if (container.cryptoManager.hasEpochKey(epoch)) {
                container.cryptoManager.encryptText(textToEncrypt, epoch, BuddiesConstants.GROUP_ID)
            } else {
                textToEncrypt
            }

            val msgRef = db.collection("messages").document()
            msgRef.set(
                mapOf(
                    "groupId" to BuddiesConstants.GROUP_ID,
                    "senderId" to uid,
                    "senderName" to senderName,
                    "senderPhotoUrl" to senderPhoto,
                    "type" to messageType,
                    "ciphertext" to ciphertext,
                    "keyEpoch" to epoch,
                    "attachmentId" to attachmentId,
                    "attachmentName" to fileName.take(255),
                    "attachmentMime" to mimeType.take(128),
                    "attachmentSize" to sizeBytes,
                    "attachmentDurationMs" to durationMs,
                    "storagePath" to storagePath,
                    "fileSha256" to sha256,
                    "deletedForEveryone" to false,
                    "edited" to false,
                    "deliveredToUids" to listOf(uid),
                    "readByUids" to listOf(uid),
                    "memberUids" to memberUids.ifEmpty { listOf(uid) },
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
                mapOf(
                    "lastMessagePreview" to "Shared ${messageType.lowercase()}: ${fileName.take(40)}",
                    "lastMessageSender" to senderName,
                    "lastMessageAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            // Promote staged upload copy into app-managed permanent media storage & index in Room
            val permanentFile = if (cleanupTemp) {
                container.localStorageManager.moveToPermanentMedia(localFile, attachmentId, messageType, fileName)
            } else {
                localFile
            }
            container.roomDb.localMediaDao().upsert(
                LocalMediaEntity(
                    attachmentId = attachmentId,
                    messageId = msgRef.id,
                    fileName = fileName,
                    mimeType = mimeType,
                    category = messageType,
                    sizeBytes = permanentFile.length().coerceAtLeast(sizeBytes),
                    localPath = permanentFile.absolutePath,
                    sha256 = sha256
                )
            )

            container.mediaTransferRepository.updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = fileName,
                    isUpload = true,
                    progressPercent = 100,
                    bytesTransferred = sizeBytes,
                    totalBytes = sizeBytes,
                    status = "COMPLETED"
                )
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Resumable upload interrupted/failed for $attachmentId", e)
            val errMsg = MediaTransferRepository.mapStorageError(e, isUpload = true)
            if (runAttemptCount < 3 && isTransientNetworkError(e)) {
                container.mediaTransferRepository.updateTransferProgress(
                    ActiveTransferState(
                        id = attachmentId,
                        fileName = fileName,
                        isUpload = true,
                        progressPercent = 0,
                        bytesTransferred = 0L,
                        totalBytes = sizeBytes,
                        status = "PAUSED",
                        errorMessage = "Network interrupted, retrying..."
                    )
                )
                Result.retry()
            } else {
                prefs.edit().remove(attachmentId).apply()
                markFailed(db, attachmentId, errMsg, fileName, sizeBytes, localFile, cleanupTemp, container)
                container.groupAndAdminRepository.logAudit("UPLOAD_ERROR", "Upload failed: $fileName", errMsg)
                Result.failure()
            }
        }
    }

    private fun isTransientNetworkError(e: Exception): Boolean {
        if (e is StorageException && e.errorCode == StorageException.ERROR_RETRY_LIMIT_EXCEEDED) {
            return true
        }
        val msg = e.message.orEmpty()
        return msg.contains("network", ignoreCase = true) ||
            msg.contains("timeout", ignoreCase = true) ||
            msg.contains("connection", ignoreCase = true) ||
            msg.contains("unavailable", ignoreCase = true)
    }

    private suspend fun markFailed(
        db: FirebaseFirestore,
        attachmentId: String,
        reason: String,
        fileName: String,
        sizeBytes: Long,
        localFile: File,
        cleanupTemp: Boolean,
        container: com.example.di.AppContainer
    ) {
        if (cleanupTemp) {
            container.localStorageManager.safeDeleteStagingFile(localFile)
        }
        // Remove incomplete UPLOADING metadata so stale unbacked attachment records never linger
        try {
            val docRef = db.collection("attachments").document(attachmentId)
            val snap = docRef.get().await()
            if (snap.exists() && snap.getString("uploadStatus") != UploadStatus.COMPLETED.name) {
                docRef.delete().await()
            }
        } catch (_: Exception) { }
        container.mediaTransferRepository.updateTransferProgress(
            ActiveTransferState(
                id = attachmentId,
                fileName = fileName,
                isUpload = true,
                progressPercent = 0,
                bytesTransferred = 0L,
                totalBytes = sizeBytes,
                status = "FAILED",
                errorMessage = reason
            )
        )
    }

    private fun createForegroundInfo(notificationId: Int, fileName: String, progress: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media Transfers",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Uploading to OUR GANG")
            .setContentText(fileName)
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }
}
