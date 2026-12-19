package com.example.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.example.data.remote.ActiveTransferState
import com.example.data.remote.DecryptedMessageItem
import com.example.model.ChatMessage
import com.example.model.Group
import com.example.model.MessageType
import com.example.model.UiState
import com.example.model.UserProfile
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.MemberAvatar
import com.example.ui.components.OurGangAvatar
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDateSeparator
import com.example.ui.components.formatDuration
import com.example.ui.components.formatTimeShort
import com.example.ui.theme.OnlineGreen
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    currentUserId: String,
    isOwner: Boolean,
    groupState: UiState<Group?>,
    members: List<UserProfile>,
    messagesState: UiState<List<DecryptedMessageItem>>,
    activeTransfers: Map<String, ActiveTransferState>,
    onBack: () -> Unit,
    onOpenGroupInfo: () -> Unit,
    onStartVoiceCall: () -> Unit,
    onStartVideoCall: () -> Unit,
    onSendText: (String, DecryptedMessageItem?, String) -> Unit,
    onEditMessage: (String, String, Long) -> Unit,
    onToggleReaction: (ChatMessage, String) -> Unit,
    onDeleteForMe: (ChatMessage) -> Unit,
    onDeleteForEveryone: (ChatMessage) -> Unit,
    onClearChatLocally: (Boolean) -> Unit,
    onSendAttachment: (Uri, String) -> Unit,
    onDownloadAttachment: (ChatMessage) -> Unit,
    onCancelUpload: (String) -> Unit,
    onDismissTransfer: (String) -> Unit,
    onOpenMediaViewer: (DecryptedMessageItem) -> Unit,
    onOpenVoiceRecorder: () -> Unit,
    onLoadMoreMessages: () -> Unit,
    onFlushOfflineQueue: () -> Unit,
    onMarkVisibleRead: (List<DecryptedMessageItem>) -> Unit,
    onTypingChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val group = (groupState as? UiState.Success)?.data
    val allMessages = (messagesState as? UiState.Success)?.data.orEmpty()

    var composerText by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replyingTo by remember { mutableStateOf<DecryptedMessageItem?>(null) }
    var editingItem by remember { mutableStateOf<DecryptedMessageItem?>(null) }
    var selectedActionMessage by remember { mutableStateOf<DecryptedMessageItem?>(null) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var clearAlsoLocalMedia by remember { mutableStateOf(false) }

    var pendingCaptionUri by remember { mutableStateOf<Uri?>(null) }
    var captionInput by remember { mutableStateOf("") }

    var needsNotifPrompt by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { needsNotifPrompt = false }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onOpenVoiceRecorder()
    }

    val photoVideoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pendingCaptionUri = uri
            captionInput = ""
        }
    }

    val documentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some providers do not support persistable URI grants; single-pass staging still reads immediately.
            }
            pendingCaptionUri = uri
            captionInput = ""
        }
    }

    val visibleMessages = remember(allMessages, searchQuery) {
        if (searchQuery.isBlank()) allMessages
        else allMessages.filter {
            it.decryptedText.contains(searchQuery, ignoreCase = true) ||
                it.raw.senderName.contains(searchQuery, ignoreCase = true) ||
                it.raw.attachmentName.contains(searchQuery, ignoreCase = true)
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(visibleMessages.size) {
        if (visibleMessages.isNotEmpty() && searchQuery.isBlank()) {
            listState.animateScrollToItem(visibleMessages.lastIndex)
        }
        onMarkVisibleRead(allMessages)
    }

    val typingNames = remember(group?.typingUids, members, currentUserId) {
        group?.typingUids.orEmpty()
            .filter { it != currentUserId }
            .mapNotNull { uid -> members.firstOrNull { it.uid == uid }?.displayName }
    }
    val onlineCount = members.count { it.online }
    val queuedCount = allMessages.count { it.isPendingLocal }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("chat_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenGroupInfo)
                            .testTag("chat_group_info_header")
                    ) {
                        OurGangAvatar(size = 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = group?.name ?: "OUR GANG",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    typingNames.isNotEmpty() -> "${typingNames.joinToString(", ")} typing..."
                                    else -> "$onlineCount of ${members.size.coerceAtLeast(1)} online • E2EE"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (typingNames.isNotEmpty()) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { searchOpen = !searchOpen }, modifier = Modifier.testTag("chat_search_button")) {
                        Icon(Icons.Default.Search, contentDescription = "Search messages")
                    }
                    IconButton(onClick = onStartVoiceCall, modifier = Modifier.testTag("chat_voice_call_button")) {
                        Icon(Icons.Default.Call, contentDescription = "Group voice call")
                    }
                    IconButton(onClick = onStartVideoCall, modifier = Modifier.testTag("chat_video_call_button")) {
                        Icon(Icons.Default.Videocam, contentDescription = "Group video call")
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }, modifier = Modifier.testTag("chat_more_button")) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Chat options")
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Group Info & Shared Media") },
                                onClick = {
                                    showOverflowMenu = false
                                    onOpenGroupInfo()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Clear Chat Locally") },
                                onClick = {
                                    showOverflowMenu = false
                                    showClearDialog = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            AnimatedVisibility(visible = searchOpen) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search messages or filenames...") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = {
                            searchQuery = ""
                            searchOpen = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Close search")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            if (needsNotifPrompt && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Enable notifications to catch OUR GANG calls & messages.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("Enable")
                        }
                    }
                }
            }

            if (queuedCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "$queuedCount offline message(s) waiting to send",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onFlushOfflineQueue) {
                            Text("Retry")
                        }
                    }
                }
            }

            ActiveTransferBanner(
                transfers = activeTransfers.values.toList(),
                onCancel = onCancelUpload,
                onDismiss = onDismissTransfer
            )

            Box(modifier = Modifier.weight(1f)) {
                when (messagesState) {
                    is UiState.Loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    is UiState.Error -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = messagesState.message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    is UiState.Success -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (visibleMessages.size >= 35) {
                                item {
                                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        TextButton(onClick = onLoadMoreMessages) {
                                            Text("Load older messages")
                                        }
                                    }
                                }
                            }
                            itemsIndexed(visibleMessages, key = { _, item -> item.raw.id }) { idx, item ->
                                val prevDate = visibleMessages.getOrNull(idx - 1)?.raw?.createdAt?.let { formatDateSeparator(it) }
                                val currDate = formatDateSeparator(item.raw.createdAt)
                                if (idx == 0 || prevDate != currDate) {
                                    DateSeparatorChip(currDate)
                                }
                                MessageBubbleRow(
                                    item = item,
                                    onLongPress = { selectedActionMessage = item },
                                    onAttachmentClick = {
                                        onOpenMediaViewer(item)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Reply or Edit Bar
            val activeReply = replyingTo
            val activeEdit = editingItem
            if (activeReply != null || activeEdit != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (activeEdit != null) Icons.Default.Edit else Icons.AutoMirrored.Filled.Reply,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (activeEdit != null) "Editing message" else "Replying to ${activeReply?.raw?.senderName}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = activeEdit?.decryptedText ?: activeReply?.decryptedText ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = {
                            replyingTo = null
                            editingItem = null
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel reply or edit")
                        }
                    }
                }
            }

            // Composer Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { showAttachmentSheet = true },
                        modifier = Modifier.testTag("chat_attach_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Attach media or document")
                    }
                    OutlinedTextField(
                        value = composerText,
                        onValueChange = { next ->
                            composerText = next
                            onTypingChanged(next.isNotBlank())
                        },
                        placeholder = { Text("Message OUR GANG...") },
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_message_input")
                    )
                    Spacer(Modifier.width(6.dp))
                    if (composerText.isNotBlank()) {
                        IconButton(
                            onClick = {
                                val textToSend = composerText.trim()
                                val editTarget = editingItem
                                if (editTarget != null) {
                                    onEditMessage(editTarget.raw.id, textToSend, editTarget.raw.keyEpoch)
                                    editingItem = null
                                } else {
                                    onSendText(textToSend, replyingTo, "")
                                    replyingTo = null
                                }
                                composerText = ""
                                onTypingChanged(false)
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .testTag("chat_send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send message",
                                tint = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    } else {
                        IconButton(
                            onClick = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    onOpenVoiceRecorder()
                                } else {
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .testTag("chat_voice_record_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Record voice message",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
        }
    }

    // Attachment Picker Modal Sheet
    if (showAttachmentSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachmentSheet = false }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Text(
                    text = "Share to OUR GANG (Up to ${formatBytes(group?.maxUploadBytes ?: 2_147_483_648L)})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                ListItem(
                    headlineContent = { Text("Photos & Videos") },
                    supportingContent = { Text("Zero-permission Android Photo Picker") },
                    leadingContent = { Icon(Icons.Default.Image, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        photoVideoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                )
                ListItem(
                    headlineContent = { Text("Documents & Large Files") },
                    supportingContent = { Text("PDFs, Office docs, archives, media up to group limit") },
                    leadingContent = { Icon(Icons.Default.AttachFile, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        documentPicker.launch(arrayOf("*/*"))
                    }
                )
                ListItem(
                    headlineContent = { Text("Voice Note") },
                    supportingContent = { Text("Record audio with live waveform preview") },
                    leadingContent = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                    modifier = Modifier.clickable {
                        showAttachmentSheet = false
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            onOpenVoiceRecorder()
                        } else {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                )
            }
        }
    }

    // Caption & Confirm Upload Dialog
    val uriToUpload = pendingCaptionUri
    if (uriToUpload != null) {
        AlertDialog(
            onDismissRequest = { pendingCaptionUri = null },
            title = { Text("Send Attachment") },
            text = {
                OutlinedTextField(
                    value = captionInput,
                    onValueChange = { captionInput = it },
                    label = { Text("Caption (optional)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSendAttachment(uriToUpload, captionInput)
                        pendingCaptionUri = null
                    },
                    modifier = Modifier.testTag("confirm_attachment_upload_button")
                ) {
                    Text("Upload & Send")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCaptionUri = null }) { Text("Cancel") }
            }
        )
    }

    // Message Action Sheet (Reactions, Reply, Forward, Edit, Copy, Share, Delete)
    val actionTarget = selectedActionMessage
    if (actionTarget != null) {
        ModalBottomSheet(onDismissRequest = { selectedActionMessage = null }) {
            Column(modifier = Modifier.padding(bottom = 24.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    listOf("❤️", "👍", "😂", "🔥", "🙏").forEach { emoji ->
                        TextButton(
                            onClick = {
                                onToggleReaction(actionTarget.raw, emoji)
                                selectedActionMessage = null
                            }
                        ) {
                            Text(emoji, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
                ListItem(
                    headlineContent = { Text("Reply") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null) },
                    modifier = Modifier.clickable {
                        replyingTo = actionTarget
                        selectedActionMessage = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Copy Text") },
                    leadingContent = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    modifier = Modifier.clickable {
                        clipboard.setText(AnnotatedString(actionTarget.decryptedText))
                        selectedActionMessage = null
                    }
                )
                ListItem(
                    headlineContent = { Text("Forward to OUR GANG") },
                    leadingContent = { Icon(Icons.Default.Forward, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onSendText(actionTarget.decryptedText, null, actionTarget.raw.senderName)
                        selectedActionMessage = null
                    }
                )
                if (actionTarget.isMine && actionTarget.raw.type == MessageType.TEXT.name && !actionTarget.raw.deletedForEveryone) {
                    ListItem(
                        headlineContent = { Text("Edit Message") },
                        leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                        modifier = Modifier.clickable {
                            editingItem = actionTarget
                            composerText = actionTarget.decryptedText
                            selectedActionMessage = null
                        }
                    )
                }
                val localPath = actionTarget.localFilePath
                if (!localPath.isNullOrBlank() && File(localPath).exists()) {
                    ListItem(
                        headlineContent = { Text("Share File") },
                        leadingContent = { Icon(Icons.Default.Share, contentDescription = null) },
                        modifier = Modifier.clickable {
                            val file = File(localPath)
                            val contentUri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = actionTarget.raw.attachmentMime.ifBlank { "*/*" }
                                putExtra(Intent.EXTRA_STREAM, contentUri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Share attachment"))
                            selectedActionMessage = null
                        }
                    )
                }
                ListItem(
                    headlineContent = { Text("Delete for Me") },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDeleteForMe(actionTarget.raw)
                        selectedActionMessage = null
                    }
                )
                if ((actionTarget.isMine || isOwner) && !actionTarget.raw.deletedForEveryone) {
                    ListItem(
                        headlineContent = { Text("Delete for Everyone", color = MaterialTheme.colorScheme.error) },
                        leadingContent = {
                            Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        modifier = Modifier.clickable {
                            onDeleteForEveryone(actionTarget.raw)
                            selectedActionMessage = null
                        }
                    )
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear Chat Locally") },
            text = {
                Column {
                    Text("This clears your local timeline view of OUR GANG. Other members still keep their messages.")
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = clearAlsoLocalMedia, onCheckedChange = { clearAlsoLocalMedia = it })
                        Text("Also delete downloaded media on this phone")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onClearChatLocally(clearAlsoLocalMedia)
                    showClearDialog = false
                }) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun DateSeparatorChip(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubbleRow(
    item: DecryptedMessageItem,
    onLongPress: () -> Unit,
    onAttachmentClick: () -> Unit
) {
    val msg = item.raw
    val isMine = item.isMine
    val bubbleColor = if (isMine) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
    else MaterialTheme.colorScheme.surfaceContainerHigh
    val msgType = MessageType.safeValueOf(msg.type)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        if (!isMine) {
            MemberAvatar(
                name = msg.senderName,
                photoUrl = msg.senderPhotoUrl,
                online = false,
                size = 30.dp
            )
            Spacer(Modifier.width(6.dp))
        }

        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isMine) 18.dp else 4.dp,
                bottomEnd = if (isMine) 4.dp else 18.dp
            ),
            color = bubbleColor,
            modifier = Modifier
                .widthIn(max = 310.dp)
                .combinedClickable(
                    onClick = {
                        if (msg.attachmentId.isNotBlank() && !msg.deletedForEveryone) {
                            onAttachmentClick()
                        }
                    },
                    onLongClick = onLongPress
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!isMine) {
                    Text(
                        text = msg.senderName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (msg.forwardedFrom.isNotBlank()) {
                    Text(
                        text = "Forwarded from ${msg.forwardedFrom}",
                        style = MaterialTheme.typography.labelSmall,
                        fontStyle = FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (msg.replyToId.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(
                                text = msg.replyToSender,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = msg.replyToPreview,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (!msg.deletedForEveryone && msg.attachmentId.isNotBlank()) {
                    AttachmentBubblePreview(
                        item = item,
                        msgType = msgType,
                        onClick = onAttachmentClick
                    )
                    Spacer(Modifier.height(4.dp))
                }

                Text(
                    text = item.decryptedText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = if (msg.deletedForEveryone) FontStyle.Italic else FontStyle.Normal,
                    color = if (msg.deletedForEveryone) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                )

                if (msg.reactions.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    val grouped = msg.reactions.values.groupingBy { it }.eachCount()
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        grouped.forEach { (emoji, count) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    text = if (count > 1) "$emoji $count" else emoji,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(3.dp))
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (msg.edited) {
                        Text(
                            text = "edited",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = if (item.isPendingLocal) item.pendingStatus else formatTimeShort(msg.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isMine && !item.isPendingLocal) {
                        val readByOthers = msg.readByUids.any { it != msg.senderId }
                        Icon(
                            imageVector = Icons.Default.DoneAll,
                            contentDescription = if (readByOthers) "Read" else "Delivered",
                            tint = if (readByOthers) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentBubblePreview(
    item: DecryptedMessageItem,
    msgType: MessageType,
    onClick: () -> Unit
) {
    val msg = item.raw
    val hasLocal = !item.localFilePath.isNullOrBlank() && File(item.localFilePath).exists()

    if (msgType == MessageType.IMAGE && hasLocal) {
        AsyncImage(
            model = File(item.localFilePath!!),
            contentDescription = msg.attachmentName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .clip(RoundedCornerShape(12.dp))
        )
    } else {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
            onClick = onClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (msgType) {
                        MessageType.IMAGE -> Icons.Default.Image
                        MessageType.VIDEO -> Icons.Default.PlayArrow
                        MessageType.VOICE, MessageType.AUDIO -> Icons.Default.GraphicEq
                        else -> Icons.Default.Description
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = msg.attachmentName.ifBlank { "Attachment" },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = buildString {
                        append(formatBytes(msg.attachmentSize))
                        if (msg.attachmentDurationMs > 0L) {
                            append(" • ${formatDuration(msg.attachmentDurationMs)}")
                        }
                        append(if (hasLocal) " • On device" else " • Tap to download")
                    }
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!hasLocal) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "Download attachment",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
