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
import com.google.firebase.storage.StorageMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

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

    companion object {
        private const val TAG = "MediaTransferRepo"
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
        try {
            val uid = requireUserId()
            val inspected = localStorageManager.inspectUriStreaming(sourceUri)

            // 1. Validate against Owner-configured attachment limit (default 2 GB)
            val maxAllowed = group.maxUploadBytes.coerceAtLeast(1_048_576L)
            if (inspected.sizeBytes > maxAllowed) {
                val maxMb = maxAllowed / (1024 * 1024)
                return@withContext Result.failure(
                    IllegalArgumentException("File exceeds the group limit of $maxMb MB set by the Owner.")
                )
            }

            // 2. Check available phone storage before staging
            val avail = localStorageManager.availableInternalBytes()
            if (avail < inspected.sizeBytes + 50L * 1024L * 1024L) {
                return@withContext Result.failure(
                    IllegalStateException("Insufficient phone storage to prepare this transfer.")
                )
            }

            val msgType = forceType ?: inferMessageType(inspected.mimeType, inspected.fileName)

            // 3. Duplicate upload prevention: check if identical SHA-256 already completed in OUR GANG
            val existingDup = db.collection("attachments")
                .whereArrayContains("memberUids", uid)
                .get()
                .await()
                .toObjects(AttachmentRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                .firstOrNull { it.sha256 == inspected.sha256 && it.uploadStatus == UploadStatus.COMPLETED.name }

            if (existingDup != null && existingDup.downloadUrl.isNotBlank()) {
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

            // 4. Copy stream into app-managed local folder so upload survives picker URI permission expiration
            val attachmentId = "att_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val localFile = localStorageManager.targetLocalFile(attachmentId, msgType.name, inspected.fileName)
            appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(localFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: return@withContext Result.failure(IllegalStateException("Unable to read selected file"))

            localMediaDao.upsert(
                LocalMediaEntity(
                    attachmentId = attachmentId,
                    messageId = "",
                    fileName = inspected.fileName,
                    mimeType = inspected.mimeType,
                    category = msgType.name,
                    sizeBytes = inspected.sizeBytes,
                    localPath = localFile.absolutePath,
                    sha256 = inspected.sha256
                )
            )

            val storagePath = "groups/${BuddiesConstants.GROUP_ID}/attachments/$uid/$attachmentId/${localFile.name}"

            // 5. Create Firestore Attachment record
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

            // 6. Enqueue WorkManager resumable background upload
            val inputData = Data.Builder()
                .putString(LargeMediaUploadWorker.KEY_ATTACHMENT_ID, attachmentId)
                .putString(LargeMediaUploadWorker.KEY_LOCAL_PATH, localFile.absolutePath)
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
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enqueue upload", e)
            adminRepository.logAudit("UPLOAD_ERROR", "Upload enqueue failed", e.localizedMessage ?: "Unknown error")
            Result.failure(e)
        }
    }

    fun cancelUpload(attachmentId: String) {
        WorkManager.getInstance(appContext).cancelUniqueWork("upload_$attachmentId")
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
        try {
            requireUserId()
            val avail = localStorageManager.availableInternalBytes()
            if (avail < expectedSize + 25L * 1024L * 1024L) {
                return@withContext Result.failure(IllegalStateException("Insufficient device storage to download file"))
            }

            val targetFile = localStorageManager.targetLocalFile(attachmentId, category, fileName)
            if (targetFile.exists() && targetFile.length() == expectedSize && expectedSize > 0) {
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

            val task = storage.reference.child(storagePath).getFile(targetFile)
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
                targetFile.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        digest.update(buf, 0, read)
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (actualSha != expectedSha256) {
                    targetFile.delete()
                    throw IllegalStateException("File integrity verification failed (SHA-256 mismatch)")
                }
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
            throw e
        } catch (e: Exception) {
            updateTransferProgress(
                ActiveTransferState(
                    id = attachmentId,
                    fileName = fileName,
                    isUpload = false,
                    progressPercent = 0,
                    bytesTransferred = 0L,
                    totalBytes = expectedSize,
                    status = "FAILED",
                    errorMessage = e.localizedMessage ?: "Download failed"
                )
            )
            adminRepository.logAudit("UPLOAD_ERROR", "Download failed: $fileName", e.localizedMessage ?: "")
            Result.failure(e)
        }
    }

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
