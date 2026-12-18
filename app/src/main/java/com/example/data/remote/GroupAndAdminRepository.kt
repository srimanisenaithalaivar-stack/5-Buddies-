package com.example.data.remote

import com.example.data.local.PreferencesStore
import com.example.model.AuditLog
import com.example.model.AuthorizedMember
import com.example.model.BuddiesConstants
import com.example.model.Group
import com.example.model.MemberSlot
import com.example.model.OwnerSettings
import com.example.model.UserProfile
import com.example.security.E2eeCryptoManager
import com.example.security.OperationType
import com.example.security.handleFirestoreError
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class GroupAndAdminRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val cryptoManager: E2eeCryptoManager,
    private val preferencesStore: PreferencesStore
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid ?: throw IllegalStateException("User must be signed in")

    fun observeGroup(): Flow<Group?> = flow {
        requireUserId()
        emit(null) // initial
        db.collection("groups").document(BuddiesConstants.GROUP_ID)
            .snapshots()
            .map { snap ->
                snap.toObject(Group::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
            .collect { group ->
                if (group != null) {
                    syncGroupEpochKeyLocally(group)
                }
                emit(group)
            }
    }

    private suspend fun syncGroupEpochKeyLocally(group: Group) {
        val uid = auth.currentUser?.uid ?: return
        val epoch = group.keyEpoch
        if (cryptoManager.hasEpochKey(epoch)) return

        val prefs = preferencesStore.preferences.first()
        if (prefs.cachedEpochNumber == epoch && prefs.cachedEpochKeyBase64.isNotBlank()) {
            cryptoManager.cacheGroupEpochKey(epoch, prefs.cachedEpochKeyBase64)
            return
        }

        val wrappedForMe = group.encryptedGroupKeys[uid]
        if (!wrappedForMe.isNullOrBlank()) {
            val unwrapped = cryptoManager.unwrapGroupKeyForSelf(wrappedForMe, epoch)
            if (unwrapped != null) {
                preferencesStore.saveCachedEpochKey(epoch, unwrapped)
                return
            }
        }

        // If owner and key map is missing, initialize epoch key and distribute to members
        if (group.ownerUid == uid && group.encryptedGroupKeys.isEmpty()) {
            distributeCurrentEpochKey(group)
        }
    }

    suspend fun distributeCurrentEpochKey(group: Group): Result<Unit> = try {
        val uid = requireUserId()
        val epoch = group.keyEpoch
        val keyBase64 = cryptoManager.generateNewGroupEpochKeyBase64()
        cryptoManager.cacheGroupEpochKey(epoch, keyBase64)
        preferencesStore.saveCachedEpochKey(epoch, keyBase64)

        val membersSnap = db.collection("authorizedMembers")
            .whereArrayContains("memberUids", uid)
            .get()
            .await()
            .toObjects(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

        val keyMap = mutableMapOf<String, String>()
        for (m in membersSnap) {
            if (m.publicKeyJson.isNotBlank()) {
                keyMap[m.uid] = cryptoManager.wrapGroupKeyForMember(keyBase64, m.publicKeyJson, epoch)
            }
        }
        if (!keyMap.containsKey(uid)) {
            keyMap[uid] = cryptoManager.wrapGroupKeyForMember(keyBase64, cryptoManager.getPublicKeyJson(), epoch)
        }

        db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
            mapOf(
                "encryptedGroupKeys" to keyMap,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "groups/${BuddiesConstants.GROUP_ID}")
        Result.failure(e)
    }

    suspend fun rotateGroupEncryptionKey(): Result<Long> = try {
        val uid = requireUserId()
        val groupSnap = db.collection("groups").document(BuddiesConstants.GROUP_ID).get().await()
        val group = groupSnap.toObject(Group::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            ?: return Result.failure(IllegalStateException("Group not found"))

        val nextEpoch = group.keyEpoch + 1L
        val newKeyBase64 = cryptoManager.generateNewGroupEpochKeyBase64()
        cryptoManager.cacheGroupEpochKey(nextEpoch, newKeyBase64)
        preferencesStore.saveCachedEpochKey(nextEpoch, newKeyBase64)

        val members = db.collection("authorizedMembers")
            .whereArrayContains("memberUids", uid)
            .get()
            .await()
            .toObjects(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

        val wrappedMap = mutableMapOf<String, String>()
        for (m in members) {
            if (m.status == "active" && m.publicKeyJson.isNotBlank()) {
                wrappedMap[m.uid] = cryptoManager.wrapGroupKeyForMember(newKeyBase64, m.publicKeyJson, nextEpoch)
            }
        }

        db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
            mapOf(
                "keyEpoch" to nextEpoch,
                "encryptedGroupKeys" to wrappedMap,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        logAudit("SECURITY", "Rotated E2EE key to epoch $nextEpoch", "Wrapped for ${wrappedMap.size} active members")
        Result.success(nextEpoch)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "groups/${BuddiesConstants.GROUP_ID}")
        Result.failure(e)
    }

    fun observeMembers(): Flow<List<UserProfile>> = flow {
        val uid = requireUserId()
        db.collection("users")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedBy { if (it.role == "owner") 0 else 1 }
            }
            .collect { emit(it) }
    }

    fun observeAuthorizedMembers(): Flow<List<AuthorizedMember>> = flow {
        val uid = requireUserId()
        db.collection("authorizedMembers")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedBy { it.slotNumber }
            }
            .collect { emit(it) }
    }

    fun observeSelfAuthorizedMember(): Flow<AuthorizedMember?> = flow {
        val uid = requireUserId()
        db.collection("authorizedMembers").document(uid)
            .snapshots()
            .map { it.toObject(AuthorizedMember::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
            .collect { emit(it) }
    }

    fun observeMemberSlots(): Flow<List<MemberSlot>> = flow {
        val uid = requireUserId()
        db.collection("memberSlots")
            .whereArrayContains("memberUids", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(MemberSlot::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedBy { it.slotNumber }
            }
            .collect { emit(it) }
    }

    fun observeOwnerSettings(): Flow<OwnerSettings?> = flow {
        requireUserId()
        db.collection("ownerSettings").document(BuddiesConstants.OWNER_SETTINGS_DOC)
            .snapshots()
            .map { it.toObject(OwnerSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
            .collect { emit(it) }
    }

    fun observeAuditLogs(): Flow<List<AuditLog>> = flow {
        val uid = requireUserId()
        db.collection("auditLogs")
            .whereEqualTo("ownerUid", uid)
            .snapshots()
            .map { snap ->
                snap.toObjects(AuditLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                    .take(60)
            }
            .collect { emit(it) }
    }

    suspend fun setOnlineStatus(online: Boolean): Result<Unit> = try {
        val uid = requireUserId()
        db.collection("users").document(uid).update(
            mapOf(
                "online" to online,
                "lastSeen" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun setTyping(typing: Boolean): Result<Unit> = try {
        val uid = requireUserId()
        val groupRef = db.collection("groups").document(BuddiesConstants.GROUP_ID)
        if (typing) {
            groupRef.update(
                mapOf(
                    "typingUids" to FieldValue.arrayUnion(uid),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } else {
            groupRef.update(
                mapOf(
                    "typingUids" to FieldValue.arrayRemove(uid),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    suspend fun updateProfilePreferences(
        displayName: String,
        about: String,
        lastSeenPrivacy: String,
        readReceiptsEnabled: Boolean,
        notificationsMuted: Boolean,
        photoUrl: String? = null
    ): Result<Unit> = try {
        val uid = requireUserId()
        val updates = mutableMapOf<String, Any>(
            "displayName" to displayName.trim().take(60),
            "about" to about.trim().take(200),
            "lastSeenPrivacy" to lastSeenPrivacy,
            "readReceiptsEnabled" to readReceiptsEnabled,
            "notificationsMuted" to notificationsMuted,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (photoUrl != null) updates["photoUrl"] = photoUrl
        db.collection("users").document(uid).update(updates).await()
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "users/${auth.currentUser?.uid}")
        Result.failure(e)
    }

    suspend fun exportKeyRecoveryBackup(passphrase: String): Result<String> = try {
        val uid = requireUserId()
        val backup = cryptoManager.exportEncryptedRecoveryBackup(passphrase)
        db.collection("users").document(uid).collection("private").document("info")
            .update(
                mapOf(
                    "encryptedKeyBackup" to backup,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        Result.success(backup)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    // --- OWNER ADMINISTRATIVE ACTIONS ---

    suspend fun updateGroupDetails(
        name: String,
        announcement: String,
        photoUrl: String? = null
    ): Result<Unit> = try {
        requireUserId()
        val updates = mutableMapOf<String, Any>(
            "name" to name.trim().take(60),
            "announcement" to announcement.trim().take(1000),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (photoUrl != null) updates["photoUrl"] = photoUrl
        db.collection("groups").document(BuddiesConstants.GROUP_ID).update(updates).await()
        logAudit("ADMIN", "Updated group settings", "Name: ${name.trim()}")
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "groups/${BuddiesConstants.GROUP_ID}")
        Result.failure(e)
    }

    suspend fun suspendOrRestoreMember(
        targetUid: String,
        slotId: String,
        suspend: Boolean
    ): Result<Unit> = try {
        requireUserId()
        val newStatus = if (suspend) "suspended" else "active"
        if (targetUid.isNotBlank()) {
            db.collection("authorizedMembers").document(targetUid).update(
                mapOf(
                    "status" to newStatus,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            val groupUpdate = if (suspend) {
                FieldValue.arrayUnion(targetUid)
            } else {
                FieldValue.arrayRemove(targetUid)
            }
            db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
                mapOf(
                    "suspendedUids" to groupUpdate,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
        db.collection("memberSlots").document(slotId).update(
            mapOf(
                "status" to newStatus,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        logAudit("SECURITY", if (suspend) "Suspended $slotId" else "Restored $slotId", "UID: $targetUid")
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "memberSlots/$slotId")
        Result.failure(e)
    }

    suspend fun revokeMemberSessions(targetUid: String, slotId: String): Result<Unit> = try {
        requireUserId()
        db.collection("memberSlots").document(slotId).update(
            mapOf(
                "sessionEpoch" to FieldValue.increment(1L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        if (targetUid.isNotBlank()) {
            db.collection("authorizedMembers").document(targetUid).update(
                mapOf(
                    "sessionEpoch" to FieldValue.increment(1L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
        logAudit("SECURITY", "Revoked active sessions for $slotId", "Incremented sessionEpoch")
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "memberSlots/$slotId")
        Result.failure(e)
    }

    suspend fun assignSlotEmail(slotId: String, email: String, label: String): Result<Unit> = try {
        requireUserId()
        db.collection("memberSlots").document(slotId).update(
            mapOf(
                "assignedEmail" to email.trim().lowercase(),
                "displayLabel" to label.trim().take(80),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        logAudit("ADMIN", "Updated $slotId assignment", "Label: $label")
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "memberSlots/$slotId")
        Result.failure(e)
    }

    suspend fun updateOwnerSettings(
        maxAttachmentBytes: Long,
        maintenanceMode: Boolean,
        maintenanceMessage: String,
        autoCacheCleanDays: Long,
        allowLargeVideoUploads: Boolean
    ): Result<Unit> = try {
        val uid = requireUserId()
        db.collection("ownerSettings").document(BuddiesConstants.OWNER_SETTINGS_DOC).set(
            mapOf(
                "ownerUid" to uid,
                "maxAttachmentBytes" to maxAttachmentBytes,
                "maintenanceMode" to maintenanceMode,
                "maintenanceMessage" to maintenanceMessage.trim().take(500),
                "autoCacheCleanDays" to autoCacheCleanDays,
                "allowLargeVideoUploads" to allowLargeVideoUploads,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        db.collection("groups").document(BuddiesConstants.GROUP_ID).update(
            mapOf(
                "maxUploadBytes" to maxAttachmentBytes,
                "maintenanceMode" to maintenanceMode,
                "updatedAt" to FieldValue.serverTimestamp()
            )
        ).await()
        logAudit(
            "ADMIN",
            "Updated attachment limit & maintenance config",
            "maxBytes=$maxAttachmentBytes maintenance=$maintenanceMode"
        )
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, "ownerSettings/config")
        Result.failure(e)
    }

    suspend fun logAudit(category: String, summary: String, details: String = "") {
        val uid = auth.currentUser?.uid ?: return
        try {
            val groupSnap = db.collection("groups").document(BuddiesConstants.GROUP_ID).get().await()
            val ownerUid = groupSnap.getString("ownerUid") ?: uid
            db.collection("auditLogs").document().set(
                mapOf(
                    "actorUid" to uid,
                    "ownerUid" to ownerUid,
                    "category" to category,
                    "summary" to summary.take(200),
                    "details" to details.take(2000),
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } catch (_: Exception) { }
    }
}
