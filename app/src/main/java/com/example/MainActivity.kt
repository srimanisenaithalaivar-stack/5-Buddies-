package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.remote.MembershipStatus
import com.example.data.remote.findActivity
import com.example.di.AppContainer
import com.example.di.AppContainerProvider
import com.example.model.CallStatus
import com.example.model.CallType
import com.example.model.ChatMessage
import com.example.model.UiState
import com.example.ui.MainBuddiesViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.ProfileSetupScreen
import com.example.ui.auth.SplashScreen
import com.example.ui.auth.UnauthorizedAccessScreen
import com.example.ui.calls.CallScreen
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.MediaViewerScreen
import com.example.ui.chat.VoiceRecorderScreen
import com.example.ui.group.GroupInfoScreen
import com.example.ui.group.MemberInfoScreen
import com.example.ui.home.HomeScreen
import com.example.ui.navigation.BuddiesRoute
import com.example.ui.owner.OwnerDashboardScreen
import com.example.ui.settings.StorageManagementScreen
import com.example.ui.theme.BuddiesTheme
import com.example.ui.theme.ThemePreference

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = AppContainerProvider.get(applicationContext)

        setContent {
            val prefs by container.preferencesStore.preferences
                .collectAsStateWithLifecycle(initialValue = com.example.data.local.UserPreferences())

            BuddiesTheme(themePreference = prefs.themePreference) {
                BuddiesRootApp(container = container, themePreference = prefs.themePreference)
            }
        }
    }
}

@Composable
private fun BuddiesRootApp(
    container: AppContainer,
    themePreference: ThemePreference
) {
    val context = LocalContext.current
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val authViewModel: AuthViewModel = viewModel(
        factory = viewModelFactory {
            initializer { AuthViewModel(container.authRepository) }
        }
    )

    val currentUser by container.authRepository.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = container.auth.currentUser)
    val authUiState by authViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (currentUser == null) {
            authViewModel.attemptAutoSignIn(context, credentialManager)
        } else {
            authViewModel.verifyMembership()
        }
    }

    LaunchedEffect(currentUser?.uid) {
        if (currentUser != null) {
            authViewModel.verifyMembership()
        }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            uiState = authUiState,
            onPhoneChange = authViewModel::updatePhoneNumber,
            onOtpChange = authViewModel::updateOtpCode,
            onSendOtp = {
                context.findActivity()?.let { act -> authViewModel.sendOtp(act) }
            },
            onVerifyOtp = authViewModel::verifyOtp,
            onBackToPhone = authViewModel::resetOtpFlow,
            onGoogleSignIn = { authViewModel.signInWithGoogle(context, credentialManager) }
        )
        return
    }

    when (val status = authUiState.membershipStatus) {
        is MembershipStatus.Checking -> {
            SplashScreen("Verifying OUR GANG membership & E2EE keys...")
        }
        is MembershipStatus.Unauthorized -> {
            UnauthorizedAccessScreen(
                reason = status.reason,
                isSuspended = false,
                onRetryVerification = authViewModel::verifyMembership,
                onSignOut = { authViewModel.signOut(credentialManager) }
            )
        }
        is MembershipStatus.Suspended -> {
            UnauthorizedAccessScreen(
                reason = status.reason,
                isSuspended = true,
                onRetryVerification = authViewModel::verifyMembership,
                onSignOut = { authViewModel.signOut(credentialManager) }
            )
        }
        is MembershipStatus.Error -> {
            UnauthorizedAccessScreen(
                reason = status.message,
                isSuspended = false,
                onRetryVerification = authViewModel::verifyMembership,
                onSignOut = { authViewModel.signOut(credentialManager) }
            )
        }
        is MembershipStatus.Authorized -> {
            if (status.needsProfileSetup) {
                ProfileSetupScreen(
                    isLoading = authUiState.isLoading,
                    errorMessage = authUiState.errorMessage,
                    onComplete = { name, about ->
                        authViewModel.completeProfile(name, about) {}
                    }
                )
            } else {
                key(status.uid) {
                    AuthenticatedBuddiesApp(
                        uid = status.uid,
                        isOwner = status.role == "owner",
                        container = container,
                        onSignOut = { authViewModel.signOut(credentialManager) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedBuddiesApp(
    uid: String,
    isOwner: Boolean,
    container: AppContainer,
    onSignOut: () -> Unit
) {
    val vm: MainBuddiesViewModel = viewModel(
        key = "buddies_vm_$uid",
        factory = viewModelFactory {
            initializer {
                MainBuddiesViewModel(
                    currentUserId = uid,
                    adminRepo = container.groupAndAdminRepository,
                    chatRepo = container.chatRepository,
                    mediaRepo = container.mediaTransferRepository,
                    callRepo = container.callRepository,
                    localStorageManager = container.localStorageManager,
                    localMediaDao = container.roomDb.localMediaDao(),
                    preferencesStore = container.preferencesStore,
                    voiceRecorderManager = container.voiceRecorderManager,
                    webRtcCallEngine = container.webRtcCallEngine,
                    cryptoManager = container.cryptoManager
                )
            }
        }
    )

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val groupState by vm.groupState.collectAsStateWithLifecycle()
    val members by vm.membersState.collectAsStateWithLifecycle()
    val authorizedMembers by vm.authorizedMembersState.collectAsStateWithLifecycle()
    val memberSlots by vm.memberSlotsState.collectAsStateWithLifecycle()
    val ownerSettings by vm.ownerSettingsState.collectAsStateWithLifecycle()
    val auditLogs by vm.auditLogsState.collectAsStateWithLifecycle()
    val messagesState by vm.messagesState.collectAsStateWithLifecycle()
    val sharedAttachments by vm.sharedAttachmentsState.collectAsStateWithLifecycle()
    val localMedia by vm.localMediaState.collectAsStateWithLifecycle()
    val activeTransfers by vm.activeTransfersState.collectAsStateWithLifecycle()
    val calls by vm.callsState.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val storageBreakdown by vm.storageBreakdown.collectAsStateWithLifecycle()
    val voiceState by vm.voiceRecordingState.collectAsStateWithLifecycle()
    val webRtcState by vm.webRtcState.collectAsStateWithLifecycle()
    val activeCallId by vm.activeCallId.collectAsStateWithLifecycle()
    val callDurationSec by vm.callDurationSec.collectAsStateWithLifecycle()
    val toastMessage by vm.toastMessage.collectAsStateWithLifecycle()

    val group = (groupState as? UiState.Success)?.data
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, uid) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.setOnline(true)
                Lifecycle.Event.ON_STOP -> {
                    vm.setOnline(false)
                    vm.setTyping(false)
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.consumeToast()
    }

    LaunchedEffect(activeCallId) {
        val callId = activeCallId
        if (!callId.isNullOrBlank()) {
            navController.navigate(BuddiesRoute.CallInterface(callId)) {
                launchSingleTop = true
            }
        }
    }

    val incomingCall = calls.firstOrNull {
        it.status == CallStatus.RINGING.name &&
            it.callerId != uid &&
            (it.targetUids.isEmpty() || it.targetUids.contains(uid)) &&
            activeCallId == null
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 0.dp)
            ) {
                NavHost(
                    navController = navController,
                    startDestination = BuddiesRoute.Home
                ) {
                    composable<BuddiesRoute.Home> {
                        HomeScreen(
                            currentUserId = uid,
                            isOwner = isOwner,
                            groupState = groupState,
                            members = members,
                            messagesState = messagesState,
                            calls = calls,
                            preferences = preferences,
                            storageBreakdown = storageBreakdown,
                            onOpenChat = { navController.navigate(BuddiesRoute.Chat) },
                            onOpenGroupInfo = { navController.navigate(BuddiesRoute.GroupInfo) },
                            onOpenMemberInfo = { mUid -> navController.navigate(BuddiesRoute.MemberInfo(mUid)) },
                            onStartGroupVoiceCall = { vm.startOutgoingCall(CallType.VOICE_GROUP, emptyList()) },
                            onStartGroupVideoCall = { vm.startOutgoingCall(CallType.VIDEO_GROUP, emptyList()) },
                            onJoinCall = { call -> vm.joinOrAcceptCall(call) },
                            onOpenStorageManagement = { navController.navigate(BuddiesRoute.StorageManagement) },
                            onOpenOwnerDashboard = { navController.navigate(BuddiesRoute.OwnerDashboard) },
                            onUpdateProfilePreferences = vm::updateProfilePreferences,
                            onSetTheme = vm::setThemePreference,
                            onExportKeyBackup = vm::exportKeyRecoveryBackup,
                            onSignOut = onSignOut
                        )
                    }

                    composable<BuddiesRoute.Chat> {
                        ChatScreen(
                            currentUserId = uid,
                            isOwner = isOwner,
                            groupState = groupState,
                            members = members,
                            messagesState = messagesState,
                            activeTransfers = activeTransfers,
                            onBack = { navController.popBackStack() },
                            onOpenGroupInfo = { navController.navigate(BuddiesRoute.GroupInfo) },
                            onStartVoiceCall = { vm.startOutgoingCall(CallType.VOICE_GROUP, emptyList()) },
                            onStartVideoCall = { vm.startOutgoingCall(CallType.VIDEO_GROUP, emptyList()) },
                            onSendText = vm::sendTextMessage,
                            onEditMessage = vm::editMessage,
                            onToggleReaction = vm::toggleReaction,
                            onDeleteForMe = vm::deleteForMe,
                            onDeleteForEveryone = vm::deleteForEveryone,
                            onClearChatLocally = vm::clearChatLocally,
                            onSendAttachment = { uri, caption -> vm.sendAttachment(uri, caption) },
                            onDownloadAttachment = vm::downloadAttachment,
                            onCancelUpload = vm::cancelUpload,
                            onDismissTransfer = { id -> container.mediaTransferRepository.clearTransfer(id) },
                            onOpenMediaViewer = { item ->
                                navController.navigate(
                                    BuddiesRoute.MediaViewer(
                                        attachmentId = item.raw.attachmentId,
                                        fileName = item.raw.attachmentName,
                                        mimeType = item.raw.attachmentMime,
                                        fileSize = item.raw.attachmentSize,
                                        senderName = item.raw.senderName,
                                        localPath = item.localFilePath ?: "",
                                        storagePath = item.raw.storagePath,
                                        sha256 = item.raw.fileSha256,
                                        category = item.raw.type
                                    )
                                )
                            },
                            onOpenVoiceRecorder = { navController.navigate(BuddiesRoute.VoiceRecorder) },
                            onLoadMoreMessages = vm::loadMoreMessages,
                            onFlushOfflineQueue = vm::flushOfflineQueue,
                            onMarkVisibleRead = vm::markVisibleRead,
                            onTypingChanged = vm::setTyping
                        )
                    }

                    composable<BuddiesRoute.GroupInfo> {
                        GroupInfoScreen(
                            currentUserId = uid,
                            group = group,
                            members = members,
                            sharedAttachments = sharedAttachments,
                            localMedia = localMedia,
                            onBack = { navController.popBackStack() },
                            onOpenMemberInfo = { mUid -> navController.navigate(BuddiesRoute.MemberInfo(mUid)) },
                            onToggleMuteNotifications = { muted ->
                                val me = members.firstOrNull { it.uid == uid }
                                vm.updateProfilePreferences(
                                    displayName = me?.displayName ?: "Buddy",
                                    about = me?.about ?: "",
                                    lastSeenPrivacy = me?.lastSeenPrivacy ?: "EVERYONE",
                                    readReceiptsEnabled = me?.readReceiptsEnabled ?: true,
                                    notificationsMuted = muted
                                )
                            },
                            onOpenAttachment = { att, local ->
                                val cat = container.mediaTransferRepository.inferMessageType(att.mimeType, att.fileName).name
                                navController.navigate(
                                    BuddiesRoute.MediaViewer(
                                        attachmentId = att.id,
                                        fileName = att.fileName,
                                        mimeType = att.mimeType,
                                        fileSize = att.sizeBytes,
                                        senderName = "OUR GANG",
                                        localPath = local ?: "",
                                        storagePath = att.storagePath,
                                        sha256 = att.sha256,
                                        category = cat
                                    )
                                )
                            }
                        )
                    }

                    composable<BuddiesRoute.MemberInfo> { entry ->
                        val route = entry.toRoute<BuddiesRoute.MemberInfo>()
                        val member = members.firstOrNull { it.uid == route.memberUid }
                        MemberInfoScreen(
                            currentUserId = uid,
                            member = member,
                            onBack = { navController.popBackStack() },
                            onStartVoiceCall = { targetUid ->
                                vm.startOutgoingCall(CallType.VOICE_1TO1, listOf(targetUid))
                            },
                            onStartVideoCall = { targetUid ->
                                vm.startOutgoingCall(CallType.VIDEO_1TO1, listOf(targetUid))
                            }
                        )
                    }

                    composable<BuddiesRoute.MediaViewer> { entry ->
                        val route = entry.toRoute<BuddiesRoute.MediaViewer>()
                        val resolved = localMedia.firstOrNull { it.attachmentId == route.attachmentId }?.localPath
                        MediaViewerScreen(
                            attachmentId = route.attachmentId,
                            fileName = route.fileName,
                            mimeType = route.mimeType,
                            fileSize = route.fileSize,
                            senderName = route.senderName,
                            localPath = route.localPath,
                            storagePath = route.storagePath,
                            sha256 = route.sha256,
                            category = route.category,
                            activeTransfer = activeTransfers[route.attachmentId],
                            resolvedLocalPath = resolved,
                            onStartDownload = {
                                vm.downloadAttachment(
                                    ChatMessage(
                                        attachmentId = route.attachmentId,
                                        attachmentName = route.fileName,
                                        attachmentMime = route.mimeType,
                                        attachmentSize = route.fileSize,
                                        storagePath = route.storagePath,
                                        fileSha256 = route.sha256,
                                        type = route.category
                                    )
                                )
                            },
                            onExportToUri = vm::exportAttachmentToUri,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<BuddiesRoute.VoiceRecorder> {
                        VoiceRecorderScreen(
                            recorderManager = vm.voiceRecorderManager,
                            voiceState = voiceState,
                            onSendVoice = vm::sendVoiceRecording,
                            onCancelAndBack = { navController.popBackStack() }
                        )
                    }

                    composable<BuddiesRoute.CallInterface> { entry ->
                        val route = entry.toRoute<BuddiesRoute.CallInterface>()
                        val session = calls.firstOrNull { it.id == route.callId }
                        CallScreen(
                            currentUserId = uid,
                            session = session,
                            webRtcState = webRtcState,
                            webRtcEngine = vm.webRtcCallEngine,
                            callDurationSec = callDurationSec,
                            onAcceptCall = vm::joinOrAcceptCall,
                            onDeclineCall = vm::declineIncomingCall,
                            onEndCall = { vm.endActiveCall(CallStatus.ENDED) },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<BuddiesRoute.StorageManagement> {
                        StorageManagementScreen(
                            storageBreakdown = storageBreakdown,
                            localMedia = localMedia,
                            autoCleanDays = preferences.autoCleanCacheDays,
                            onRefresh = vm::refreshStorageBreakdown,
                            onClearCache = vm::clearCache,
                            onDeleteItem = vm::deleteLocalMediaItem,
                            onDeleteCategory = vm::deleteLocalCategory,
                            onSetAutoCleanDays = vm::setAutoCleanDays,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable<BuddiesRoute.OwnerDashboard> {
                        OwnerDashboardScreen(
                            isOwner = isOwner,
                            group = group,
                            ownerSettings = ownerSettings,
                            memberSlots = memberSlots,
                            authorizedMembers = authorizedMembers,
                            users = members,
                            sharedAttachments = sharedAttachments,
                            auditLogs = auditLogs,
                            onBack = { navController.popBackStack() },
                            onUpdateGroupDetails = vm::updateGroupDetails,
                            onRotateKeyEpoch = vm::rotateGroupEncryptionKey,
                            onSuspendOrRestoreMember = vm::suspendOrRestoreMember,
                            onRevokeMemberSessions = vm::revokeMemberSessions,
                            onAssignSlotEmail = vm::assignSlotEmail,
                            onUpdateOwnerSettings = vm::updateOwnerSettings,
                            onDeleteCloudAttachment = vm::deleteCloudAttachmentAsOwner
                        )
                    }
                }
            }
        }

        // Incoming Call Overlay Banner
        if (incomingCall != null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 8.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp, vertical = 42.dp)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Incoming ${incomingCall.callType.replace("_", " ")}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${incomingCall.callerName} is calling OUR GANG",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    TextButton(
                        onClick = { vm.declineIncomingCall(incomingCall.id) }
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = "Decline", tint = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = { vm.joinOrAcceptCall(incomingCall) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                    ) {
                        Icon(Icons.Default.Call, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Join")
                    }
                }
            }
        }
    }
}
