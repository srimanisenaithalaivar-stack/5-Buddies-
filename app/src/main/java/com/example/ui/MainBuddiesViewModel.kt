package com.example.ui

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.calls.WebRtcCallEngine
import com.example.data.local.LocalMediaDao
import com.example.data.local.LocalMediaEntity
import com.example.data.local.LocalStorageManager
import com.example.data.local.PreferencesStore
import com.example.data.local.StorageBreakdown
import com.example.data.local.UserPreferences
import com.example.data.remote.ActiveTransferState
import com.example.data.remote.CallRepository
import com.example.data.remote.ChatRepository
import com.example.data.remote.DecryptedMessageItem
import com.example.data.remote.GroupAndAdminRepository
import com.example.data.remote.MediaTransferRepository
import com.example.media.VoiceRecorderManager
import com.example.model.AttachmentRecord
import com.example.model.AuditLog
import com.example.model.AuthorizedMember
import com.example.model.CallSession
import com.example.model.CallStatus
import com.example.model.CallType
import com.example.model.ChatMessage
import com.example.model.Group
import com.example.model.MemberSlot
import com.example.model.MessageType
import com.example.model.OwnerSettings
import com.example.model.UiState
import com.example.model.UserProfile
import com.example.security.E2eeCryptoManager
import com.example.security.unwrapFirestoreError
import com.example.ui.theme.ThemePreference
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.PeerConnection
import java.io.File

class MainBuddiesViewModel(
    val currentUserId: String,
    private val adminRepo: GroupAndAdminRepository,
    private val chatRepo: ChatRepository,
    private val mediaRepo: MediaTransferRepository,
    private val callRepo: CallRepository,
    private val localStorageManager: LocalStorageManager,
    private val localMediaDao: LocalMediaDao,
    val preferencesStore: PreferencesStore,
    val voiceRecorderManager: VoiceRecorderManager,
    val webRtcCallEngine: WebRtcCallEngine,
    val cryptoManager: E2eeCryptoManager
) : ViewModel() {

    private val _pageLimit = MutableStateFlow(40)
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage = _toastMessage.asStateFlow()

    private val _storageBreakdown = MutableStateFlow(StorageBreakdown())
    val storageBreakdown = _storageBreakdown.asStateFlow()

    private val _activeCallId = MutableStateFlow<String?>(null)
    val activeCallId = _activeCallId.asStateFlow()

    private val _callDurationSec = MutableStateFlow(0L)
    val callDurationSec = _callDurationSec.asStateFlow()

    private var callTimerJob: Job? = null
    private var iceObserverJob: Job? = null
    private var callDocObserverJob: Job? = null
    private val processedIceIds = HashSet<String>()
    private var remoteOfferHandled = false
    private var remoteAnswerApplied = false

    companion object {
        private const val TAG = "MainBuddiesVM"
        private const val STOP_TIMEOUT = 5000L
    }

    val preferences: StateFlow<UserPreferences> = preferencesStore.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), UserPreferences())

    val groupState: StateFlow<UiState<Group?>> = adminRepo.observeGroup()
        .map<Group?, UiState<Group?>> { UiState.Success(it) }
        .catch { err ->
            val root = unwrapFirestoreError(err)
            Log.w(TAG, "Error observing group", root)
            emit(UiState.Error(root.message ?: "Unable to load OUR GANG"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), UiState.Loading)

    val membersState: StateFlow<List<UserProfile>> = adminRepo.observeMembers()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val authorizedMembersState: StateFlow<List<AuthorizedMember>> = adminRepo.observeAuthorizedMembers()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val selfAuthorizedState: StateFlow<AuthorizedMember?> = adminRepo.observeSelfAuthorizedMember()
        .catch { err -> unwrapFirestoreError(err); emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), null)

    val memberSlotsState: StateFlow<List<MemberSlot>> = adminRepo.observeMemberSlots()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val ownerSettingsState: StateFlow<OwnerSettings?> = adminRepo.observeOwnerSettings()
        .catch { err -> unwrapFirestoreError(err); emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), null)

    val auditLogsState: StateFlow<List<AuditLog>> = adminRepo.observeAuditLogs()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val messagesState: StateFlow<UiState<List<DecryptedMessageItem>>> = chatRepo.observeMessages(_pageLimit)
        .map<List<DecryptedMessageItem>, UiState<List<DecryptedMessageItem>>> { UiState.Success(it) }
        .catch { err ->
            val root = unwrapFirestoreError(err)
            Log.w(TAG, "Error observing messages", root)
            emit(UiState.Error(root.message ?: "Failed to load messages"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), UiState.Loading)

    val sharedAttachmentsState: StateFlow<List<AttachmentRecord>> = mediaRepo.observeSharedAttachments()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val localMediaState: StateFlow<List<LocalMediaEntity>> = localMediaDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val activeTransfersState: StateFlow<Map<String, ActiveTransferState>> = mediaRepo.activeTransfers

    val callsState: StateFlow<List<CallSession>> = callRepo.observeCalls()
        .catch { err -> unwrapFirestoreError(err); emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT), emptyList())

    val voiceRecordingState = voiceRecorderManager.state
    val webRtcState = webRtcCallEngine.state

    init {
        viewModelScope.launch {
            adminRepo.setOnlineStatus(true)
            refreshStorageBreakdown()
            val prefs = preferences.value
            if (prefs.autoCleanCacheDays > 0) {
                localStorageManager.cleanExpiredCache(prefs.autoCleanCacheDays)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceRecorderManager.stopAndReleaseAll()
        webRtcCallEngine.endCall()
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    private fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun loadMoreMessages() {
        _pageLimit.update { it + 30 }
    }

    fun setOnline(online: Boolean) {
        viewModelScope.launch { adminRepo.setOnlineStatus(online) }
    }

    fun setTyping(typing: Boolean) {
        viewModelScope.launch { adminRepo.setTyping(typing) }
    }

    fun sendTextMessage(
        text: String,
        replyTo: DecryptedMessageItem? = null,
        forwardedFrom: String = ""
    ) {
        val group = (groupState.value as? UiState.Success)?.data ?: return
        if (group.maintenanceMode && group.ownerUid != currentUserId) {
            showToast("OUR GANG is temporarily in maintenance mode.")
            return
        }
        val me = membersState.value.firstOrNull { it.uid == currentUserId }
        viewModelScope.launch {
            val res = chatRepo.sendTextMessage(
                plaintext = text,
                senderName = me?.displayName ?: "Buddy",
                senderPhotoUrl = me?.photoUrl ?: "",
                group = group,
                replyTo = replyTo,
                forwardedFrom = forwardedFrom
            )
            res.onFailure { showToast(it.localizedMessage ?: "Queued offline for delivery") }
        }
    }

    fun flushOfflineQueue() {
        val group = (groupState.value as? UiState.Success)?.data ?: return
        viewModelScope.launch { chatRepo.flushQueuedMessages(group) }
    }

    fun editMessage(messageId: String, newText: String, keyEpoch: Long) {
        viewModelScope.launch {
            chatRepo.editMessage(messageId, newText, keyEpoch)
                .onFailure { showToast(it.localizedMessage ?: "Edit failed") }
        }
    }

    fun toggleReaction(message: ChatMessage, emoji: String) {
        viewModelScope.launch { chatRepo.toggleReaction(message, emoji) }
    }

    fun deleteForMe(message: ChatMessage) {
        viewModelScope.launch {
            chatRepo.deleteForMe(message)
                .onSuccess { refreshStorageBreakdown() }
        }
    }

    fun deleteForEveryone(message: ChatMessage) {
        viewModelScope.launch {
            chatRepo.deleteForEveryone(message)
                .onSuccess { refreshStorageBreakdown() }
                .onFailure { showToast("Not authorized to delete this message for everyone") }
        }
    }

    fun clearChatLocally(deleteLocalMedia: Boolean) {
        viewModelScope.launch {
            chatRepo.clearChatLocally(deleteLocalMedia)
                .onSuccess {
                    refreshStorageBreakdown()
                    showToast("Chat history cleared on this device")
                }
        }
    }

    fun markVisibleRead(messages: List<DecryptedMessageItem>) {
        val me = membersState.value.firstOrNull { it.uid == currentUserId }
        viewModelScope.launch {
            chatRepo.markMessagesDeliveredAndRead(messages, me?.readReceiptsEnabled ?: true)
        }
    }

    fun sendAttachment(uri: Uri, caption: String = "", forceType: MessageType? = null, durationMs: Long = 0L) {
        val group = (groupState.value as? UiState.Success)?.data ?: return
        val me = membersState.value.firstOrNull { it.uid == currentUserId }
        viewModelScope.launch {
            val res = mediaRepo.enqueueAttachmentUpload(
                sourceUri = uri,
                senderName = me?.displayName ?: "Buddy",
                senderPhotoUrl = me?.photoUrl ?: "",
                group = group,
                caption = caption,
                forceType = forceType,
                durationMs = durationMs
            )
            res.onFailure { showToast(it.localizedMessage ?: "Upload could not start") }
        }
    }

    fun cancelUpload(attachmentId: String) {
        mediaRepo.cancelUpload(attachmentId)
    }

    fun sendVoiceRecording() {
        val pair = voiceRecorderManager.consumeRecordedFile() ?: return
        val (file, durationMs) = pair
        sendAttachment(
            uri = Uri.fromFile(file),
            caption = "Voice note (${durationMs / 1000}s)",
            forceType = MessageType.VOICE,
            durationMs = durationMs
        )
    }

    fun downloadAttachment(message: ChatMessage) {
        if (message.storagePath.isBlank() || message.attachmentId.isBlank()) return
        viewModelScope.launch {
            val res = mediaRepo.downloadAttachmentStreaming(
                attachmentId = message.attachmentId,
                messageId = message.id,
                storagePath = message.storagePath,
                fileName = message.attachmentName,
                mimeType = message.attachmentMime,
                category = message.type,
                expectedSize = message.attachmentSize,
                expectedSha256 = message.fileSha256
            )
            res.onSuccess { refreshStorageBreakdown() }
                .onFailure { showToast(it.localizedMessage ?: "Download failed") }
        }
    }

    fun exportAttachmentToUri(localPath: String, destinationUri: Uri) {
        viewModelScope.launch {
            mediaRepo.exportAttachmentToUri(localPath, destinationUri)
                .onSuccess { showToast("Saved copy successfully") }
                .onFailure { showToast(it.localizedMessage ?: "Failed to save copy") }
        }
    }

    // --- LOCAL STORAGE MANAGEMENT ---

    fun refreshStorageBreakdown() {
        viewModelScope.launch {
            _storageBreakdown.value = localStorageManager.computeStorageBreakdown()
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            val freed = localStorageManager.clearCache()
            refreshStorageBreakdown()
            showToast("Cleared ${freed / 1024} KB of cache")
        }
    }

    fun deleteLocalMediaItem(item: LocalMediaEntity) {
        viewModelScope.launch {
            localStorageManager.deleteLocalMediaItem(item)
            refreshStorageBreakdown()
            showToast("Deleted ${item.fileName} from phone")
        }
    }

    fun deleteLocalCategory(category: String) {
        viewModelScope.launch {
            localStorageManager.deleteLocalMediaByCategory(category)
            refreshStorageBreakdown()
            showToast("Removed local $category files")
        }
    }

    // --- WEBRTC VOICE & VIDEO CALLING ---

    fun startOutgoingCall(callType: CallType, targetUids: List<String>) {
        val group = (groupState.value as? UiState.Success)?.data ?: return
        val me = membersState.value.firstOrNull { it.uid == currentUserId }
        val isVideo = callType == CallType.VIDEO_1TO1 || callType == CallType.VIDEO_GROUP

        viewModelScope.launch {
            val res = callRepo.startCall(
                callerName = me?.displayName ?: "Buddy",
                callType = callType,
                targetUids = targetUids,
                memberUids = group.memberUids
            )
            res.onSuccess { callId ->
                _activeCallId.value = callId
                attachWebRtcForCall(callId, isCaller = true, enableVideo = isVideo, memberUids = group.memberUids)
            }.onFailure {
                showToast(it.localizedMessage ?: "Unable to start call")
            }
        }
    }

    fun joinOrAcceptCall(call: CallSession) {
        val isVideo = call.callType == CallType.VIDEO_1TO1.name || call.callType == CallType.VIDEO_GROUP.name
        _activeCallId.value = call.id
        attachWebRtcForCall(
            callId = call.id,
            isCaller = false,
            enableVideo = isVideo,
            memberUids = call.memberUids
        )
    }

    private fun attachWebRtcForCall(
        callId: String,
        isCaller: Boolean,
        enableVideo: Boolean,
        memberUids: List<String>
    ) {
        processedIceIds.clear()
        remoteOfferHandled = false
        remoteAnswerApplied = false

        webRtcCallEngine.startPeerConnection(
            enableVideo = enableVideo,
            onIceCandidateGenerated = { ice ->
                viewModelScope.launch {
                    callRepo.publishIceCandidate(
                        callId = callId,
                        sdpMid = ice.sdpMid ?: "0",
                        sdpMLineIndex = ice.sdpMLineIndex,
                        candidate = ice.sdp,
                        memberUids = memberUids
                    )
                }
            },
            onConnectionStateChanged = { state ->
                if (state == PeerConnection.IceConnectionState.CONNECTED) {
                    startCallTimer()
                } else if (state == PeerConnection.IceConnectionState.DISCONNECTED) {
                    webRtcCallEngine.restartIce()
                }
            }
        )

        if (isCaller) {
            webRtcCallEngine.createOffer { offerSdp ->
                viewModelScope.launch { callRepo.publishOffer(callId, offerSdp) }
            }
        }

        callDocObserverJob?.cancel()
        callDocObserverJob = viewModelScope.launch {
            callRepo.observeCallSession(callId).collect { session ->
                if (session == null) return@collect
                if (isCaller && session.sdpAnswer.isNotBlank() && !remoteAnswerApplied) {
                    remoteAnswerApplied = true
                    webRtcCallEngine.applyRemoteAnswer(session.sdpAnswer)
                    startCallTimer()
                } else if (!isCaller && session.sdpOffer.isNotBlank() && !remoteOfferHandled) {
                    remoteOfferHandled = true
                    webRtcCallEngine.handleRemoteOfferAndCreateAnswer(session.sdpOffer) { answerSdp ->
                        viewModelScope.launch { callRepo.acceptCallWithAnswer(callId, answerSdp) }
                    }
                }
                if (session.status == CallStatus.ENDED.name || session.status == CallStatus.DECLINED.name) {
                    cleanupActiveCallLocal()
                }
            }
        }

        iceObserverJob?.cancel()
        iceObserverJob = viewModelScope.launch {
            callRepo.observeIceCandidates(callId).collect { list ->
                for (c in list) {
                    if (c.senderId != currentUserId && processedIceIds.add(c.id)) {
                        webRtcCallEngine.addRemoteIceCandidate(c.sdpMid, c.sdpMLineIndex.toInt(), c.candidate)
                    }
                }
            }
        }
    }

    private fun startCallTimer() {
        if (callTimerJob != null) return
        _callDurationSec.value = 0L
        callTimerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                _callDurationSec.update { it + 1L }
            }
        }
    }

    fun endActiveCall(status: CallStatus = CallStatus.ENDED) {
        val callId = _activeCallId.value
        val dur = _callDurationSec.value
        cleanupActiveCallLocal()
        if (callId != null) {
            viewModelScope.launch { callRepo.endOrDeclineCall(callId, status, dur) }
        }
    }

    fun declineIncomingCall(callId: String) {
        viewModelScope.launch { callRepo.endOrDeclineCall(callId, CallStatus.DECLINED, 0L) }
    }

    private fun cleanupActiveCallLocal() {
        callTimerJob?.cancel()
        callTimerJob = null
        callDocObserverJob?.cancel()
        callDocObserverJob = null
        iceObserverJob?.cancel()
        iceObserverJob = null
        _callDurationSec.value = 0L
        _activeCallId.value = null
        webRtcCallEngine.endCall()
    }

    // --- SETTINGS & OWNER DASHBOARD ACTIONS ---

    fun setThemePreference(theme: ThemePreference) {
        viewModelScope.launch { preferencesStore.setTheme(theme) }
    }

    fun setAutoCleanDays(days: Int) {
        viewModelScope.launch { preferencesStore.setAutoCleanDays(days) }
    }

    fun updateProfilePreferences(
        displayName: String,
        about: String,
        lastSeenPrivacy: String,
        readReceiptsEnabled: Boolean,
        notificationsMuted: Boolean
    ) {
        viewModelScope.launch {
            adminRepo.updateProfilePreferences(
                displayName = displayName,
                about = about,
                lastSeenPrivacy = lastSeenPrivacy,
                readReceiptsEnabled = readReceiptsEnabled,
                notificationsMuted = notificationsMuted
            ).onSuccess { showToast("Profile & privacy settings saved") }
                .onFailure { showToast(it.localizedMessage ?: "Failed to update settings") }
        }
    }

    fun exportKeyRecoveryBackup(passphrase: String) {
        viewModelScope.launch {
            adminRepo.exportKeyRecoveryBackup(passphrase)
                .onSuccess { showToast("Encrypted E2EE key backup saved securely") }
                .onFailure { showToast(it.localizedMessage ?: "Backup failed") }
        }
    }

    fun updateGroupDetails(name: String, announcement: String) {
        viewModelScope.launch {
            adminRepo.updateGroupDetails(name, announcement)
                .onSuccess { showToast("OUR GANG settings updated") }
                .onFailure { showToast("Only Owner can edit group settings") }
        }
    }

    fun rotateGroupEncryptionKey() {
        viewModelScope.launch {
            adminRepo.rotateGroupEncryptionKey()
                .onSuccess { epoch -> showToast("Rotated group key to Epoch $epoch") }
                .onFailure { showToast(it.localizedMessage ?: "Key rotation failed") }
        }
    }

    fun suspendOrRestoreMember(targetUid: String, slotId: String, suspend: Boolean) {
        viewModelScope.launch {
            adminRepo.suspendOrRestoreMember(targetUid, slotId, suspend)
                .onSuccess { showToast(if (suspend) "Member suspended" else "Member restored") }
                .onFailure { showToast(it.localizedMessage ?: "Action failed") }
        }
    }

    fun revokeMemberSessions(targetUid: String, slotId: String) {
        viewModelScope.launch {
            adminRepo.revokeMemberSessions(targetUid, slotId)
                .onSuccess { showToast("Active sessions revoked for $slotId") }
                .onFailure { showToast(it.localizedMessage ?: "Revoke failed") }
        }
    }

    fun assignSlotEmail(slotId: String, email: String, label: String) {
        viewModelScope.launch {
            adminRepo.assignSlotEmail(slotId, email, label)
                .onSuccess { showToast("Updated $slotId assignment") }
                .onFailure { showToast(it.localizedMessage ?: "Failed to assign slot") }
        }
    }

    fun updateOwnerSettings(
        maxAttachmentBytes: Long,
        maintenanceMode: Boolean,
        maintenanceMessage: String,
        autoCacheCleanDays: Long,
        allowLargeVideoUploads: Boolean
    ) {
        viewModelScope.launch {
            adminRepo.updateOwnerSettings(
                maxAttachmentBytes = maxAttachmentBytes,
                maintenanceMode = maintenanceMode,
                maintenanceMessage = maintenanceMessage,
                autoCacheCleanDays = autoCacheCleanDays,
                allowLargeVideoUploads = allowLargeVideoUploads
            ).onSuccess { showToast("Owner configuration saved") }
                .onFailure { showToast(it.localizedMessage ?: "Update failed") }
        }
    }

    fun deleteCloudAttachmentAsOwner(attachment: AttachmentRecord) {
        viewModelScope.launch {
            mediaRepo.deleteCloudAttachmentAsOwner(attachment)
                .onSuccess { showToast("Removed shared file from cloud") }
                .onFailure { showToast(it.localizedMessage ?: "Delete failed") }
        }
    }
}
