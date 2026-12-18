package com.example.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.StorageBreakdown
import com.example.data.local.UserPreferences
import com.example.data.remote.DecryptedMessageItem
import com.example.model.CallSession
import com.example.model.CallType
import com.example.model.Group
import com.example.model.UiState
import com.example.model.UserProfile
import com.example.ui.components.MemberAvatar
import com.example.ui.components.OurGangAvatar
import com.example.ui.components.formatDuration
import com.example.ui.components.formatTimeShort
import com.example.ui.settings.SettingsTabContent
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.ThemePreference

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    currentUserId: String,
    isOwner: Boolean,
    groupState: UiState<Group?>,
    members: List<UserProfile>,
    messagesState: UiState<List<DecryptedMessageItem>>,
    calls: List<CallSession>,
    preferences: UserPreferences,
    storageBreakdown: StorageBreakdown,
    onOpenChat: () -> Unit,
    onOpenGroupInfo: () -> Unit,
    onOpenMemberInfo: (String) -> Unit,
    onStartGroupVoiceCall: () -> Unit,
    onStartGroupVideoCall: () -> Unit,
    onJoinCall: (CallSession) -> Unit,
    onOpenStorageManagement: () -> Unit,
    onOpenOwnerDashboard: () -> Unit,
    onUpdateProfilePreferences: (String, String, String, Boolean, Boolean) -> Unit,
    onSetTheme: (ThemePreference) -> Unit,
    onExportKeyBackup: (String) -> Unit,
    onSignOut: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val group = (groupState as? UiState.Success)?.data
    val messages = (messagesState as? UiState.Success)?.data.orEmpty()
    val unreadCount = messages.count { !it.isMine && !it.raw.readByUids.contains(currentUserId) }
    val onlineCount = members.count { it.online }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        val navItems = listOf(
            Triple("Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
            Triple("Calls", Icons.Filled.Call, Icons.Outlined.Call),
            Triple("Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
        )

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OurGangAvatar(size = 38.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "BUDDIES",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    text = "OUR GANG • Private 5-member circle",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    },
                    actions = {
                        if (isOwner) {
                            IconButton(
                                onClick = onOpenOwnerDashboard,
                                modifier = Modifier.testTag("home_owner_dashboard_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AdminPanelSettings,
                                    contentDescription = "Owner Dashboard",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(
                            onClick = { selectedTab = 2 },
                            modifier = Modifier.testTag("home_settings_shortcut")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "Settings"
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        navItems.forEachIndexed { index, (label, selectedIcon, unselectedIcon) ->
                            NavigationBarItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == index) selectedIcon else unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("bottom_nav_${label.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(Modifier.height(12.dp))
                        navItems.forEachIndexed { index, (label, selectedIcon, unselectedIcon) ->
                            NavigationRailItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == index) selectedIcon else unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    when (selectedTab) {
                        0 -> ChatsTabContent(
                            group = group,
                            members = members,
                            latestMessage = messages.lastOrNull(),
                            unreadCount = unreadCount,
                            onlineCount = onlineCount,
                            onOpenChat = onOpenChat,
                            onOpenGroupInfo = onOpenGroupInfo,
                            onOpenMemberInfo = onOpenMemberInfo
                        )
                        1 -> CallsTabContent(
                            calls = calls,
                            onStartGroupVoiceCall = onStartGroupVoiceCall,
                            onStartGroupVideoCall = onStartGroupVideoCall,
                            onJoinCall = onJoinCall
                        )
                        2 -> SettingsTabContent(
                            currentUserId = currentUserId,
                            isOwner = isOwner,
                            me = members.firstOrNull { it.uid == currentUserId },
                            preferences = preferences,
                            storageBreakdown = storageBreakdown,
                            onOpenStorageManagement = onOpenStorageManagement,
                            onOpenOwnerDashboard = onOpenOwnerDashboard,
                            onUpdateProfilePreferences = onUpdateProfilePreferences,
                            onSetTheme = onSetTheme,
                            onExportKeyBackup = onExportKeyBackup,
                            onSignOut = onSignOut
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatsTabContent(
    group: Group?,
    members: List<UserProfile>,
    latestMessage: DecryptedMessageItem?,
    unreadCount: Int,
    onlineCount: Int,
    onOpenChat: () -> Unit,
    onOpenGroupInfo: () -> Unit,
    onOpenMemberInfo: (String) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!group?.announcement.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Campaign,
                            contentDescription = "Announcement",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = group?.announcement ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        // Single prominent OUR GANG conversation card
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenChat)
                    .testTag("our_gang_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OurGangAvatar(size = 62.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = group?.name ?: "OUR GANG",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = formatTimeShort(latestMessage?.raw?.createdAt ?: group?.lastMessageAt),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (unreadCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val preview = when {
                                    latestMessage != null -> "${latestMessage.raw.senderName}: ${latestMessage.decryptedText}"
                                    !group?.lastMessagePreview.isNullOrBlank() -> group?.lastMessagePreview ?: ""
                                    else -> "Tap to start chatting securely"
                                }
                                Text(
                                    text = preview,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (unreadCount > 0) {
                                    Spacer(Modifier.width(8.dp))
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ) {
                                        Text("$unreadCount")
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(OnlineGreen)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$onlineCount of ${members.size.coerceAtLeast(1)} online",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "E2EE Epoch ${group?.keyEpoch ?: 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        // Five-member circle strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Circle Members (${members.size}/5)",
                    style = MaterialTheme.typography.titleMedium
                )
                FilledTonalButton(
                    onClick = onOpenGroupInfo,
                    modifier = Modifier.testTag("view_group_info_button")
                ) {
                    Text("Group Info")
                }
            }
        }

        items(members, key = { it.uid }) { member ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenMemberInfo(member.uid) }
                    .testTag("member_row_${member.uid}")
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MemberAvatar(
                        name = member.displayName,
                        photoUrl = member.photoUrl,
                        online = member.online
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = member.displayName.ifBlank { "Member" },
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (member.role == "owner") {
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = "OWNER",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = if (member.online) "Online now"
                            else if (member.lastSeenPrivacy == "HIDDEN") "Last seen hidden"
                            else "Last seen ${formatTimeShort(member.lastSeen)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (member.online) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CallsTabContent(
    calls: List<CallSession>,
    onStartGroupVoiceCall: () -> Unit,
    onStartGroupVideoCall: () -> Unit,
    onJoinCall: (CallSession) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = "OUR GANG Group Calling",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Encrypted peer-to-peer WebRTC voice and video calls strictly for the five circle members.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = onStartGroupVoiceCall,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("group_voice_call_button")
                        ) {
                            Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Voice Call")
                        }
                        FilledTonalButton(
                            onClick = onStartGroupVideoCall,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("group_video_call_button")
                        ) {
                            Icon(Icons.Default.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Video Call")
                        }
                    }
                }
            }
        }

        if (calls.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    androidx.compose.foundation.Image(
                        painter = painterResource(id = R.drawable.img_empty_vault),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(160.dp, 120.dp)
                            .clip(RoundedCornerShape(18.dp))
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("No calls yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Start a private voice or video call with OUR GANG above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            item {
                Text("Recent Call History", style = MaterialTheme.typography.titleMedium)
            }
            items(calls, key = { it.id }) { call ->
                val isVideo = call.callType == CallType.VIDEO_1TO1.name || call.callType == CallType.VIDEO_GROUP.name
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Call,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${call.callerName} • ${call.callType.replace("_", " ")}",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "${call.status} • ${formatTimeShort(call.createdAt)}" +
                                    if (call.durationSec > 0) " • ${formatDuration(call.durationSec * 1000L)}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (call.status == "RINGING" || call.status == "ACTIVE") {
                            FilledTonalButton(onClick = { onJoinCall(call) }) {
                                Text("Join")
                            }
                        }
                    }
                }
            }
        }
    }
}
