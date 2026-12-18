package com.example.ui.navigation

import kotlinx.serialization.Serializable

sealed interface BuddiesRoute {
    @Serializable data object Home : BuddiesRoute
    @Serializable data object Chat : BuddiesRoute
    @Serializable data object GroupInfo : BuddiesRoute
    @Serializable data class MemberInfo(val memberUid: String) : BuddiesRoute
    @Serializable data class MediaViewer(
        val attachmentId: String,
        val fileName: String,
        val mimeType: String,
        val fileSize: Long,
        val senderName: String,
        val localPath: String,
        val storagePath: String,
        val sha256: String,
        val category: String
    ) : BuddiesRoute
    @Serializable data object VoiceRecorder : BuddiesRoute
    @Serializable data class CallInterface(val callId: String) : BuddiesRoute
    @Serializable data object StorageManagement : BuddiesRoute
    @Serializable data object OwnerDashboard : BuddiesRoute
}
