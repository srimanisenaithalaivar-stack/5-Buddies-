package com.example.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.data.local.LocalMediaDao
import com.example.data.local.LocalMediaEntity
import com.example.data.local.LocalStorageManager
import com.example.model.AttachmentRecord
import com.example.model.BuddiesConstants
import com.example.model.Group
import com.example.model.MessageType
import com.example.model.UploadStatus
import com.example.security.E2eeCryptoManager
import com.example.security.OperationType
import com.example.security.handleFirestoreError
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ActiveTransferState(
    val id: String,
    val fileName: String,
    val isUpload: Boolean,
    val progressPercent: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val status: String, // RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED
    val errorMessage: String = ""
)

class MediaTransferRepository(
    private val appContext: Context,
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val storage: FirebaseStorage,
    private val cryptoManager: E2eeCryptoManager,
    private val localMediaDao: LocalMediaDao,
    private val localStorageManager: LocalStorageManager,
    private val adminRepository: GroupAndAdminRepository
) {
    private val _activeTransfers = MutableStateFlow<Map<String, ActiveTransferState>>(emptyMap())
    val activeTransfers = _activeTransfers.asStateFlow()
    private val inFlightDownloads = ConcurrentHashMap.newKeySet<String>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val TAG = "MediaTransferRepo"

        /**
         * Translates Firebase Storage and I/O failures into clear, distinct messages.
         */
        fun mapStorageError(error: Throwable, isUpload: Boolean): String {
            val storageEx = error as? StorageException
            val code = storageEx?.errorCode
            val msg = error.message.orEmpty()

            return when {
                code == StorageException.ERROR_BUCKET_NOT_FOUND ||
                    code == StorageException.ERROR_PROJECT_NOT_FOUND ||
                    msg.contains("bucket", ignoreCase = true) ||
                    msg.contains("404", ignoreCase = true) && msg.contains("Not Found", ignoreCase = true) ->
                    "Firebase Storage is not enabled or its bucket was not found. Enable Storage in Firebase Console and deploy storage.rules."

                code == StorageException.ERROR_OBJECT_NOT_FOUND ||
                    msg.contains("does not exist at location", ignoreCase = true) ->
                    if (isUpload) {
                        "Storage location was not found. Confirm Firebase Storage is enabled in Firebase Console and deploy storage.rules."
                    } else {
                        "This file no longer exists in cloud storage (it may have been deleted or Storage is not enabled)."
                    }

                code == StorageException.ERROR_NOT_AUTHENTICATED ->
                    "You are not signed in. Please sign in again and retry."

                code == StorageException.ERROR_NOT_AUTHORIZED ||
                    msg.contains("permission", ignoreCase = true) ->
                    "Access denied by Firebase Storage security rules. Confirm your OUR GANG membership and deployed storage.rules."

                code == StorageException.ERROR_QUOTA_EXCEEDED ->
                    "Firebase Storage quota exceeded. Ask the Owner to review Storage usage in Firebase Console."

                code == StorageException.ERROR_RETRY_LIMIT_EXCEEDED ||
                    msg.contains("network", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) ||
                    msg.contains("connection", ignoreCase = true) ->
                    "Network connection interrupted during transfer. Please check your internet and retry."

                code == StorageException.ERROR_INVALID_CHECKSUM ->
                    "File integrity checksum mismatch. Please retry the transfer."

                code == StorageException.ERROR_CANCELED ->
                    "Transfer was cancelled."

                else -> error.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: if (isUpload) "Upload failed. Please try again." else "Download failed. Please try again."
            }
        }
    }

    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User must be signed in")

    fun observeSharedAttachments(): Flow<List<AttachmentRecord>> = flow {
        val uid = requireUserId()
        db.collection("attachments")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(AttachmentRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            }
            .collect { emit(it) }
    }

    fun updateTransferProgress(state: ActiveTransferState) {
        _activeTransfers.update { current -> current + (state.id to state) }
    }

    fun clearTransfer(id: String) {
        _activeTransfers.update { current -> current - id }
    }

    fun inferMessageType(mimeType: String, fileName: String): MessageType {
        val lowerName = fileName.lowercase()
        return when {
            mimeType.startsWith("image/") -> MessageType.IMAGE
            mimeType.startsWith("video/") -> MessageType.VIDEO
            mimeType.startsWith("audio/") -> MessageType.AUDIO
            mimeType == "application/pdf" ||
                lowerName.endsWith(".pdf") ||
                lowerName.endsWith(".doc") ||
                lowerName.endsWith(".docx") ||
                lowerName.endsWith(".xls") ||
                lowerName.endsWith(".xlsx") ||
                lowerName.endsWith(".ppt") ||
                lowerName.endsWith(".pptx") ||
                lowerName.endsWith(".txt") -> MessageType.DOCUMENT
            else -> MessageType.DOCUMENT
        }
    }

    /**
     * Stages a user-selected file (Photo Picker / SAF / Voice recording) into app cache via streaming,
     * validates size against Owner's configured limit and device free storage, prevents duplicate
     * identical uploads by SHA-256, and enqueues a WorkManager resumable upload.
     */
    suspend fun enqueueAttachmentUpload(
        sourceUri: Uri,
        senderName: String,
        senderPhotoUrl: String,
        group: Group,
        caption: String = "",
        forceType: MessageType? = null,
        durationMs: Long = 0L
    ): Result<String> = withContext(Dispatchers.IO) {
        val attachmentId = "att_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        var stagedFile: File? = null
        try {
            val uid = requireUserId()
            val maxAllowed = group.maxUploadBytes.coerceAtLeast(1_048_576L)

            // 1. Single-pass metadata query + streaming copy into app staging cache + SHA-256 + size/storage validation
            val (inspected, tempFile) = localStorageManager.stageAndInspectUriStreaming(
                uri = sourceUri,
                maxAllowedBytes = maxAllowed,
                stagingFileProvider = { fileName ->
                    localStorageManager.createStagingFile(attachmentId, fileName)
                }
            )
            stagedFile = tempFile

            val msgType = forceType ?: inferMessageType(inspected.mimeType, inspected.fileName)

            // 2. Duplicate upload prevention: check if identical SHA-256 already completed in OUR GANG
            val existingDup = db.collection("attachments")
                .whereArrayContains("memberUids", uid)
                .get()
                .await()
                .toObjects(AttachmentRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                .firstOrNull { it.sha256 == inspected.sha256 && it.uploadStatus == UploadStatus.COMPLETED.name }

            if (existingDup != null && existingDup.downloadUrl.isNotBlank()) {
                localStorageManager.safeDeleteStagingFile(tempFile)
                stagedFile = null
                createAttachmentMessageDoc(
                    uid = uid,
                    senderName = senderName,
                    senderPhotoUrl = senderPhotoUrl,
                    group = group,
                    attachmentId = existingDup.id,
                    fileName = inspected.fileName,
                    mimeType = inspected.mimeType,
                    sizeBytes = inspected.sizeBytes,
                    durationMs = durationMs,
                    storagePath = existingDup.storagePath,
                    sha256 = existingDup.sha256,
                    msgType = msgType,
                    caption = caption
                )
                return@withContext Result.success(existingDup.id)
            }

            val storageFileName = localStorageManager.sanitizeFileName(inspected.fileName)
            val storagePath = "groups/${BuddiesConstants.GROUP_ID}/attachments/$uid/$attachmentId/$storageFileName"

            // 3. Create Firestore Attachment record (chat message is NOT published until upload completes)
            db.collection("attachments").document(attachmentId).set(
                mapOf(
                    "groupId" to BuddiesConstants.GROUP_ID,
                    "uploaderId" to uid,
                    "fileName" to inspected.fileName.take(255),
                    "mimeType" to inspected.mimeType.take(128),
                    "sizeBytes" to inspected.sizeBytes,
                    "sha256" to inspected.sha256,
                    "storagePath" to storagePath,
                    "uploadStatus" to UploadStatus.UPLOADING.name,
                    "keyEpoch" to group.keyEpoch,
                    "memberUids" to group.memberUids.ifEmpty { listOf(uid) },
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = inspected.fileName,
                    isUpload = true,
                    progressPercent = 0,
                    bytesTransferred = 0L,
                    totalBytes = inspected.sizeBytes,
                    status = "RUNNING"
                )
            )

            // 4. Enqueue WorkManager resumable background upload from staged copy
            val inputData = Data.Builder()
                .putString(LargeMediaUploadWorker.KEY_ATTACHMENT_ID, attachmentId)
                .putString(LargeMediaUploadWorker.KEY_LOCAL_PATH, tempFile.absolutePath)
                .putString(LargeMediaUploadWorker.KEY_STORAGE_PATH, storagePath)
                .putString(LargeMediaUploadWorker.KEY_FILE_NAME, inspected.fileName)
                .putString(LargeMediaUploadWorker.KEY_MIME_TYPE, inspected.mimeType)
                .putLong(LargeMediaUploadWorker.KEY_SIZE_BYTES, inspected.sizeBytes)
                .putString(LargeMediaUploadWorker.KEY_SHA256, inspected.sha256)
                .putString(LargeMediaUploadWorker.KEY_MESSAGE_TYPE, msgType.name)
                .putString(LargeMediaUploadWorker.KEY_CAPTION, caption)
                .putString(LargeMediaUploadWorker.KEY_SENDER_NAME, senderName)
                .putString(LargeMediaUploadWorker.KEY_SENDER_PHOTO, senderPhotoUrl)
                .putLong(LargeMediaUploadWorker.KEY_DURATION_MS, durationMs)
                .putLong(LargeMediaUploadWorker.KEY_EPOCH, group.keyEpoch)
                .putBoolean(LargeMediaUploadWorker.KEY_CLEANUP_TEMP, true)
                .putStringArray(LargeMediaUploadWorker.KEY_MEMBER_UIDS, group.memberUids.ifEmpty { listOf(uid) }.toTypedArray())
                .build()

            val workRequest = OneTimeWorkRequestBuilder<LargeMediaUploadWorker>()
                .setInputData(inputData)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .addTag("upload_$attachmentId")
                .build()

            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "upload_$attachmentId",
                ExistingWorkPolicy.KEEP,
                workRequest
            )

            Result.success(attachmentId)
        } catch (e: CancellationException) {
            stagedFile?.let { localStorageManager.safeDeleteStagingFile(it) }
            throw e
        } catch (e: Exception) {
            stagedFile?.let { localStorageManager.safeDeleteStagingFile(it) }
            Log.e(TAG, "Failed to enqueue upload", e)
            val errMsg = mapStorageError(e, isUpload = true)
            adminRepository.logAudit("UPLOAD_ERROR", "Upload enqueue failed", errMsg)
            Result.failure(IllegalStateException(errMsg, e))
        }
    }

    fun cancelUpload(attachmentId: String) {
        WorkManager.getInstance(appContext).cancelUniqueWork("upload_$attachmentId")
        val prefs = appContext.getSharedPreferences("buddies_upload_sessions", Context.MODE_PRIVATE)
        prefs.edit().remove(attachmentId).apply()
        localStorageManager.deleteStagingFilesForAttachment(attachmentId)
        updateTransferProgress(
            ActiveTransferState(
                id = attachmentId,
                fileName = _activeTransfers.value[attachmentId]?.fileName ?: "Attachment",
                isUpload = true,
                progressPercent = 0,
                bytesTransferred = 0,
                totalBytes = _activeTransfers.value[attachmentId]?.totalBytes ?: 0L,
                status = "CANCELLED"
            )
        )
        cleanupScope.launch {
            try {
                val docRef = db.collection("attachments").document(attachmentId)
                val snap = docRef.get().await()
                if (snap.exists() && snap.getString("uploadStatus") == UploadStatus.UPLOADING.name) {
                    docRef.delete().await()
                }
            } catch (_: Exception) { }
        }
    }

    suspend fun createAttachmentMessageDoc(
        uid: String,
        senderName: String,
        senderPhotoUrl: String,
        group: Group,
        attachmentId: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        durationMs: Long,
        storagePath: String,
        sha256: String,
        msgType: MessageType,
        caption: String
    ): Result<String> = try {
        val textToEncrypt = caption.ifBlank { fileName }
        val epoch = group.keyEpoch.coerceAtLeast(1L)
        val ciphertext = if (cryptoManager.hasEpochKey(epoch)) {
            cryptoManager.encryptText(textToEncrypt, epoch, BuddiesConstants.GROUP_ID)
        } else {
            textToEncrypt
        }
        val docRef = db.collection("messages").document()
        docRef.set(
            mapOf(
                "groupId" to BuddiesConstants.GROUP_ID,
                "senderId" to uid,
                "senderName" to senderName,
                "senderPhotoUrl" to senderPhotoUrl,
                "type" to msgType.name,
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
                "memberUids" to group.memberUids.ifEmpty { listOf(uid) },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()

        db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
            mapOf(
                "lastMessagePreview" to "Shared ${msgType.name.lowercase()}: ${fileName.take(40)}",
                "lastMessageSender" to senderName,
                "lastMessageAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(docRef.id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.CREATE, "messages")
        Result.failure(e)
    }

    /**
     * Streams attachment download from Firebase Storage directly to app-managed local storage
     * without loading the file into RAM, verifying SHA-256 integrity after completion.
     */
    suspend fun downloadAttachmentStreaming(
        attachmentId: String,
        messageId: String,
        storagePath: String,
        fileName: String,
        mimeType: String,
        category: String,
        expectedSize: Long,
        expectedSha256: String
    ): Result<File> = withContext(Dispatchers.IO) {
        val targetFile = localStorageManager.targetLocalFile(attachmentId, category, fileName)
        if (targetFile.exists() && expectedSize > 0L && targetFile.length() == expectedSize) {
            localMediaDao.upsert(
                LocalMediaEntity(
                    attachmentId = attachmentId,
                    messageId = messageId,
                    fileName = fileName,
                    mimeType = mimeType,
                    category = category,
                    sizeBytes = targetFile.length(),
                    localPath = targetFile.absolutePath,
                    sha256 = expectedSha256
                )
            )
            return@withContext Result.success(targetFile)
        }

        if (!inFlightDownloads.add(attachmentId)) {
            return@withContext Result.failure(IllegalStateException("Download is already in progress"))
        }

        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        try {
            requireUserId()
            val avail = localStorageManager.availableInternalBytes()
            if (avail < expectedSize + 25L * 1024L * 1024L) {
                return@withContext Result.failure(IllegalStateException("Insufficient device storage to download file"))
            }

            updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = fileName,
                    isUpload = false,
                    progressPercent = 0,
                    bytesTransferred = 0L,
                    totalBytes = expectedSize,
                    status = "RUNNING"
                )
            )

            partFile.parentFile?.mkdirs()
            if (partFile.exists()) partFile.delete()

            val task = storage.reference.child(storagePath).getFile(partFile)
            task.addOnProgressListener { snap ->
                val total = snap.totalByteCount.coerceAtLeast(expectedSize).coerceAtLeast(1L)
                val pct = ((snap.bytesTransferred * 100L) / total).toInt().coerceIn(0, 100)
                updateTransferProgress(
                    ActiveTransferState(
                        id = attachmentId,
                        fileName = fileName,
                        isUpload = false,
                        progressPercent = pct,
                        bytesTransferred = snap.bytesTransferred,
                        totalBytes = total,
                        status = "RUNNING"
                    )
                )
            }
            task.await()

            // Verify file integrity if SHA-256 was recorded
            if (expectedSha256.isNotBlank()) {
                val digest = MessageDigest.getInstance("SHA-256")
                partFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        digest.update(buf, 0, read)
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (actualSha != expectedSha256) {
                    partFile.delete()
                    throw IllegalStateException("File integrity verification failed (SHA-256 mismatch)")
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            localMediaDao.upsert(
                LocalMediaEntity(
                    attachmentId = attachmentId,
                    messageId = messageId,
                    fileName = fileName,
                    mimeType = mimeType,
                    category = category,
                    sizeBytes = targetFile.length(),
                    localPath = targetFile.absolutePath,
                    sha256 = expectedSha256
                )
            )
            updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = fileName,
                    isUpload = false,
                    progressPercent = 100,
                    bytesTransferred = targetFile.length(),
                    totalBytes = targetFile.length(),
                    status = "COMPLETED"
                )
            )
            Result.success(targetFile)
        } catch (e: CancellationException) {
            if (partFile.exists()) partFile.delete()
            throw e
        } catch (e: Exception) {
            if (partFile.exists()) partFile.delete()
            val errMsg = mapStorageError(e, isUpload = false)
            updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = fileName,
                    isUpload = false,
                    progressPercent = 0,
                    bytesTransferred = 0L,
                    totalBytes = expectedSize,
                    status = "FAILED",
                    errorMessage = errMsg
                )
            )
            adminRepository.logAudit("UPLOAD_ERROR", "Download failed: $fileName", errMsg)
            Result.failure(IllegalStateException(errMsg, e))
        } finally {
            inFlightDownloads.remove(attachmentId)
        }
    }

    suspend fun exportAttachmentToUri(localPath: String, destinationUri: Uri): Result<Unit> =
        localStorageManager.exportFileToUri(File(localPath), destinationUri)

    suspend fun deleteCloudAttachmentAsOwner(attachment: AttachmentRecord): Result<Unit> = try {
        requireUserId()
        if (attachment.storagePath.isNotBlank()) {
            try {
                storage.reference.child(attachment.storagePath).delete().await()
            } catch (_: Exception) { }
        }
        db.collection("attachments").document(attachment.id).delete().await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.DELETE, "attachments/${attachment.id}")
        Result.failure(e)
    }
}
