package com.example.data.remote

import com.example.data.local.HiddenMessageDao
import com.example.data.local.HiddenMessageEntity
import com.example.data.local.LocalMediaDao
import com.example.data.local.LocalStorageManager
import com.example.data.local.PendingMessageDao
import com.example.data.local.PendingMessageEntity
import com.example.data.local.PreferencesStore
import com.example.model.BuddiesConstants
import com.example.model.ChatMessage
import com.example.model.Group
import com.example.model.MessageType
import com.example.security.E2eeCryptoManager
import com.example.security.OperationType
import com.example.security.handleFirestoreError
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

data class DecryptedMessageItem(
    val raw: ChatMessage,
    val decryptedText: String,
    val isMine: Boolean,
    val isPendingLocal: Boolean = false,
    val pendingStatus: String = "",
    val localFilePath: String? = null
)

class ChatRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val storage: FirebaseStorage,
    private val cryptoManager: E2eeCryptoManager,
    private val pendingDao: PendingMessageDao,
    private val hiddenDao: HiddenMessageDao,
    private val localMediaDao: LocalMediaDao,
    private val localStorageManager: LocalStorageManager,
    private val preferencesStore: PreferencesStore
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User must be signed in")

    fun observeMessages(pageLimit: Flow<Int>): Flow<List<DecryptedMessageItem>> = flow {
        val uid = requireUserId()
        val remoteFlow = db.collection("messages")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(ChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

        combine(
            remoteFlow,
            pendingDao.observePending(uid),
            hiddenDao.observeHiddenIds(uid),
            localMediaDao.observeAll(),
            preferencesStore.preferences
        ) { remoteList, pendingList, hiddenIds, localMediaList, prefs ->
            Pair(
                Triple(remoteList, pendingList, hiddenIds),
                Pair(localMediaList, prefs)
            )
        }.combine(pageLimit) { combined, limit ->
            val (remoteList, pendingList, hiddenIds) = combined.first
            val (localMediaList, prefs) = combined.second
            val hiddenSet = hiddenIds.toHashSet()
            val mediaByAttachment = localMediaList.associateBy { it.attachmentId }

            val visibleRemote = remoteList
                .filter { msg ->
                    !hiddenSet.contains(msg.id) &&
                        !msg.deletedForUids.contains(uid) &&
                        (msg.createdAt?.toDate()?.time ?: Long.MAX_VALUE) > prefs.chatClearedBeforeMs
                }
                .sortedBy { it.createdAt?.toDate()?.time ?: System.currentTimeMillis() }
                .takeLast(limit)

            val decryptedRemote = visibleRemote.map { msg ->
                val text = if (msg.deletedForEveryone) {
                    "This message was deleted"
                } else {
                    cryptoManager.decryptText(msg.ciphertext, msg.keyEpoch, msg.groupId)
                }
                val localPath = if (msg.attachmentId.isNotBlank()) {
                    mediaByAttachment[msg.attachmentId]?.localPath
                } else null
                DecryptedMessageItem(
                    raw = msg,
                    decryptedText = text,
                    isMine = msg.senderId == uid,
                    localFilePath = localPath
                )
            }

            val pendingMapped = pendingList.map { p ->
                DecryptedMessageItem(
                    raw = ChatMessage(
                        id = p.localId,
                        groupId = BuddiesConstants.GROUP_ID,
                        senderId = p.senderId,
                        senderName = p.senderName,
                        senderPhotoUrl = p.senderPhotoUrl,
                        type = p.type,
                        replyToId = p.replyToId,
                        replyToSender = p.replyToSender,
                        replyToPreview = p.replyToPreview,
                        forwardedFrom = p.forwardedFrom,
                        attachmentName = p.attachmentName,
                        attachmentSize = p.attachmentSize,
                        attachmentDurationMs = p.attachmentDurationMs
                    ),
                    decryptedText = p.plaintext,
                    isMine = true,
                    isPendingLocal = true,
                    pendingStatus = p.status
                )
            }

            decryptedRemote + pendingMapped
        }.collect { emit(it) }
    }

    suspend fun sendTextMessage(
        plaintext: String,
        senderName: String,
        senderPhotoUrl: String,
        group: Group,
        replyTo: DecryptedMessageItem? = null,
        forwardedFrom: String = ""
    ): Result<Unit> {
        val uid = requireUserId()
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Message cannot be empty"))

        val localId = "local_${UUID.randomUUID()}"
        val pending = PendingMessageEntity(
            localId = localId,
            senderId = uid,
            senderName = senderName,
            senderPhotoUrl = senderPhotoUrl,
            type = MessageType.TEXT.name,
            plaintext = trimmed,
            replyToId = replyTo?.raw?.id ?: "",
            replyToSender = replyTo?.raw?.senderName ?: "",
            replyToPreview = replyTo?.decryptedText?.take(120) ?: "",
            forwardedFrom = forwardedFrom,
            status = "QUEUED"
        )
        pendingDao.upsert(pending)
        return flushSinglePending(pending, group)
    }

    suspend fun flushQueuedMessages(group: Group) {
        val uid = auth.currentUser?.uid ?: return
        val queued = pendingDao.getQueuedOnce(uid)
        for (item in queued) {
            if (item.type == MessageType.TEXT.name) {
                flushSinglePending(item, group)
            }
        }
    }

    private suspend fun flushSinglePending(pending: PendingMessageEntity, group: Group): Result<Unit> {
        val docRef = db.collection("messages").document()
        return try {
            val epoch = group.keyEpoch.coerceAtLeast(1L)
            val encrypted = if (cryptoManager.hasEpochKey(epoch)) {
                cryptoManager.encryptText(pending.plaintext, epoch, BuddiesConstants.GROUP_ID)
            } else {
                pending.plaintext
            }

            val payload = mutableMapOf<String, Any>(
                "groupId" to BuddiesConstants.GROUP_ID,
                "senderId" to pending.senderId,
                "senderName" to pending.senderName,
                "senderPhotoUrl" to pending.senderPhotoUrl,
                "type" to pending.type,
                "ciphertext" to encrypted,
                "keyEpoch" to epoch,
                "deletedForEveryone" to false,
                "edited" to false,
                "deliveredToUids" to listOf(pending.senderId),
                "readByUids" to listOf(pending.senderId),
                "memberUids" to group.memberUids.ifEmpty { listOf(pending.senderId) },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (pending.replyToId.isNotBlank()) {
                payload["replyToId"] = pending.replyToId
                payload["replyToSender"] = pending.replyToSender
                payload["replyToPreview"] = pending.replyToPreview
            }
            if (pending.forwardedFrom.isNotBlank()) {
                payload["forwardedFrom"] = pending.forwardedFrom
            }

            docRef.set(payload).await()
            pendingDao.deleteById(pending.localId)

            db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
                mapOf(
                    "lastMessagePreview" to "Encrypted message",
                    "lastMessageSender" to pending.senderName,
                    "lastMessageAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingDao.upsert(pending.copy(status = "FAILED", errorMessage = e.localizedMessage ?: "Pending sync"))
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun editMessage(messageId: String, newPlaintext: String, keyEpoch: Long): Result<Unit> = try {
        requireUserId()
        val encrypted = if (cryptoManager.hasEpochKey(keyEpoch)) {
            cryptoManager.encryptText(newPlaintext.trim(), keyEpoch, BuddiesConstants.GROUP_ID)
        } else {
            newPlaintext.trim()
        }
        db.collection("messages").document(messageId).update(
            mapOf(
                "ciphertext" to encrypted,
                "edited" to true,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "messages/$messageId")
        Result.failure(e)
    }

    suspend fun toggleReaction(message: ChatMessage, emoji: String): Result<Unit> = try {
        val uid = requireUserId()
        val nextReactions = message.reactions.toMutableMap()
        if (nextReactions[uid] == emoji) {
            nextReactions.remove(uid)
        } else {
            nextReactions[uid] = emoji
        }
        db.collection("messages").document(message.id).update(
            mapOf(
                "reactions" to nextReactions,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "messages/${message.id}")
        Result.failure(e)
    }

    /**
     * DELETE FOR ME: hides message only for the current user and deletes local file if present.
     * Never touches other members' copies or cloud storage.
     */
    suspend fun deleteForMe(message: ChatMessage): Result<Unit> = try {
        val uid = requireUserId()
        hiddenDao.hideMessage(HiddenMessageEntity(messageId = message.id, userId = uid))
        if (message.attachmentId.isNotBlank()) {
            localMediaDao.getByAttachmentId(message.attachmentId)?.let { local ->
                localStorageManager.deleteLocalMediaItem(local)
            }
        }
        try {
            db.collection("messages").document(message.id).update(
                mapOf(
                    "deletedForUids" to FieldValue.arrayUnion(uid),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (_: Exception) { }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * DELETE FOR EVERYONE: tombstones message globally (sender or Owner only) and cleans up
     * cloud attachment only when no other active messages reference it.
     */
    suspend fun deleteForEveryone(message: ChatMessage): Result<Unit> = try {
        requireUserId()
        db.collection("messages").document(message.id).update(
            mapOf(
                "deletedForEveryone" to true,
                "ciphertext" to "deleted",
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()

        if (message.attachmentId.isNotBlank()) {
            localMediaDao.getByAttachmentId(message.attachmentId)?.let { local ->
                localStorageManager.deleteLocalMediaItem(local)
            }
            if (message.storagePath.isNotBlank()) {
                // Safe reference check before cloud deletion
                val refs = db.collection("messages")
                    .whereArrayContains("memberUids", auth.currentUser?.uid ?: "")
                    .get()
                    .await()
                    .toObjects(ChatMessage::class.java)
                    .count { it.attachmentId == message.attachmentId && !it.deletedForEveryone && it.id != message.id }
                if (refs == 0) {
                    try {
                        storage.reference.child(message.storagePath).delete().await()
                        db.collection("attachments").document(message.attachmentId).delete().await()
                    } catch (_: Exception) { }
                }
            }
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "messages/${message.id}")
        Result.failure(e)
    }

    /**
     * CLEAR CHAT: clears conversation locally on this device only.
     */
    suspend fun clearChatLocally(deleteLocalMedia: Boolean = false): Result<Unit> = try {
        requireUserId()
        preferencesStore.setChatClearedBefore(System.currentTimeMillis())
        if (deleteLocalMedia) {
            localStorageManager.deleteAllLocalMedia()
        }
        Result.success(Unit)
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun markMessagesDeliveredAndRead(messages: List<DecryptedMessageItem>, readReceiptsEnabled: Boolean) {
        val uid = auth.currentUser?.uid ?: return
        for (item in messages.takeLast(25)) {
            if (item.isPendingLocal || item.isMine) continue
            val msg = item.raw
            val needsDelivered = !msg.deliveredToUids.contains(uid)
            val needsRead = readReceiptsEnabled && !msg.readByUids.contains(uid)
            if (needsDelivered || needsRead) {
                val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
                if (needsDelivered) updates["deliveredToUids"] = FieldValue.arrayUnion(uid)
                if (needsRead) updates["readByUids"] = FieldValue.arrayUnion(uid)
                try {
                    db.collection("messages").document(msg.id).update(updates).await()
                } catch (_: Exception) { }
            }
        }
    }
}
