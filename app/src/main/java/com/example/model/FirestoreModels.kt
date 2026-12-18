package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class MessageType {
    TEXT, IMAGE, VIDEO, DOCUMENT, AUDIO, VOICE, SYSTEM;
    companion object {
        fun safeValueOf(raw: String?): MessageType =
            entries.firstOrNull { it.name == raw } ?: TEXT
    }
}

enum class CallType {
    VOICE_1TO1, VIDEO_1TO1, VOICE_GROUP, VIDEO_GROUP;
    companion object {
        fun safeValueOf(raw: String?): CallType =
            entries.firstOrNull { it.name == raw } ?: VOICE_1TO1
    }
}

enum class CallStatus {
    RINGING, ACTIVE, ENDED, MISSED, DECLINED;
    companion object {
        fun safeValueOf(raw: String?): CallStatus =
            entries.firstOrNull { it.name == raw } ?: ENDED
    }
}

enum class UploadStatus {
    UPLOADING, PAUSED, COMPLETED, FAILED;
    companion object {
        fun safeValueOf(raw: String?): UploadStatus =
            entries.firstOrNull { it.name == raw } ?: UPLOADING
    }
}

@Keep
@IgnoreExtraProperties
data class MemberSlot(
    @DocumentId val id: String = "",
    val slotNumber: Long = 1L,
    val role: String = "member",
    val status: String = "active",
    val claimedUid: String = "",
    val assignedEmail: String = "",
    val displayLabel: String = "",
    val sessionEpoch: Long = 1L,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AuthorizedMember(
    @DocumentId val id: String = "",
    val uid: String = "",
    val slotId: String = "",
    val slotNumber: Long = 1L,
    val role: String = "member",
    val status: String = "active",
    val sessionEpoch: Long = 1L,
    val publicKeyJson: String = "",
    val keyFingerprint: String = "",
    val authMethod: String = "phone",
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val uid: String = "",
    val displayName: String = "",
    val about: String = "Hey there! I'm on BUDDIES.",
    val photoUrl: String = "",
    val role: String = "member",
    val online: Boolean = false,
    val lastSeen: Timestamp? = null,
    val lastSeenPrivacy: String = "EVERYONE",
    val readReceiptsEnabled: Boolean = true,
    val notificationsMuted: Boolean = false,
    val fcmToken: String = "",
    val keyFingerprint: String = "",
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserPrivateInfo(
    @DocumentId val id: String = "",
    val uid: String = "",
    val phoneMasked: String = "",
    val email: String = "",
    val encryptedKeyBackup: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Group(
    @DocumentId val id: String = "",
    val name: String = "OUR GANG",
    val photoUrl: String = "",
    val announcement: String = "",
    val ownerUid: String = "",
    val memberUids: List<String> = emptyList(),
    val suspendedUids: List<String> = emptyList(),
    val maxUploadBytes: Long = 2_147_483_648L,
    val maintenanceMode: Boolean = false,
    val keyEpoch: Long = 1L,
    val encryptedGroupKeys: Map<String, String> = emptyMap(),
    val typingUids: List<String> = emptyList(),
    val lastMessagePreview: String = "",
    val lastMessageSender: String = "",
    val lastMessageAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val groupId: String = "our_gang",
    val senderId: String = "",
    val senderName: String = "",
    val senderPhotoUrl: String = "",
    val type: String = MessageType.TEXT.name,
    val ciphertext: String = "",
    val keyEpoch: Long = 1L,
    val replyToId: String = "",
    val replyToSender: String = "",
    val replyToPreview: String = "",
    val forwardedFrom: String = "",
    val attachmentId: String = "",
    val attachmentName: String = "",
    val attachmentMime: String = "",
    val attachmentSize: Long = 0L,
    val attachmentDurationMs: Long = 0L,
    val storagePath: String = "",
    val fileSha256: String = "",
    val reactions: Map<String, String> = emptyMap(),
    val deletedForUids: List<String> = emptyList(),
    val deletedForEveryone: Boolean = false,
    val edited: Boolean = false,
    val deliveredToUids: List<String> = emptyList(),
    val readByUids: List<String> = emptyList(),
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AttachmentRecord(
    @DocumentId val id: String = "",
    val groupId: String = "our_gang",
    val uploaderId: String = "",
    val fileName: String = "",
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val storagePath: String = "",
    val downloadUrl: String = "",
    val uploadStatus: String = UploadStatus.UPLOADING.name,
    val failureReason: String = "",
    val keyEpoch: Long = 1L,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallSession(
    @DocumentId val id: String = "",
    val groupId: String = "our_gang",
    val callerId: String = "",
    val callerName: String = "",
    val callType: String = CallType.VOICE_1TO1.name,
    val status: String = CallStatus.RINGING.name,
    val targetUids: List<String> = emptyList(),
    val activeParticipantUids: List<String> = emptyList(),
    val sdpOffer: String = "",
    val sdpAnswer: String = "",
    val durationSec: Long = 0L,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class IceCandidateRecord(
    @DocumentId val id: String = "",
    val senderId: String = "",
    val sdpMid: String = "",
    val sdpMLineIndex: Long = 0L,
    val candidate: String = "",
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AppNotification(
    @DocumentId val id: String = "",
    val groupId: String = "our_gang",
    val recipientUid: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val type: String = "MESSAGE",
    val title: String = "",
    val body: String = "",
    val read: Boolean = false,
    val memberUids: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class OwnerSettings(
    @DocumentId val id: String = "",
    val ownerUid: String = "",
    val maxAttachmentBytes: Long = 2_147_483_648L,
    val maintenanceMode: Boolean = false,
    val maintenanceMessage: String = "",
    val autoCacheCleanDays: Long = 14L,
    val allowLargeVideoUploads: Boolean = true,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AuditLog(
    @DocumentId val id: String = "",
    val actorUid: String = "",
    val ownerUid: String = "",
    val category: String = "ADMIN",
    val summary: String = "",
    val details: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

object BuddiesConstants {
    const val GROUP_ID = "our_gang"
    const val GROUP_NAME_DEFAULT = "OUR GANG"
    const val MAX_MEMBERS = 5
    const val DEFAULT_MAX_UPLOAD_BYTES = 2_147_483_648L // 2 GB
    const val OWNER_SETTINGS_DOC = "config"
}
