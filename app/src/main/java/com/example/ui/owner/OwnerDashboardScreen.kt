package com.example.ui.owner

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AttachmentRecord
import com.example.model.AuditLog
import com.example.model.AuthorizedMember
import com.example.model.Group
import com.example.model.MemberSlot
import com.example.model.OwnerSettings
import com.example.model.UserProfile
import com.example.ui.components.formatBytes
import com.example.ui.components.formatTimeShort

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OwnerDashboardScreen(
    isOwner: Boolean,
    group: Group?,
    ownerSettings: OwnerSettings?,
    memberSlots: List<MemberSlot>,
    authorizedMembers: List<AuthorizedMember>,
    users: List<UserProfile>,
    sharedAttachments: List<AttachmentRecord>,
    auditLogs: List<AuditLog>,
    onBack: () -> Unit,
    onUpdateGroupDetails: (String, String) -> Unit,
    onRotateKeyEpoch: () -> Unit,
    onSuspendOrRestoreMember: (String, String, Boolean) -> Unit,
    onRevokeMemberSessions: (String, String) -> Unit,
    onAssignSlotEmail: (String, String, String) -> Unit,
    onUpdateOwnerSettings: (Long, Boolean, String, Long, Boolean) -> Unit,
    onDeleteCloudAttachment: (AttachmentRecord) -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var editingSlot by remember { mutableStateOf<MemberSlot?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Owner Dashboard")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("owner_dashboard_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        if (!isOwner) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text("Restricted: Member 1 (Owner) only.", style = MaterialTheme.typography.titleLarge)
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Controls") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("5 Slots") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Cloud") })
                Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("Logs") })
            }

            when (selectedTab) {
                0 -> OwnerControlsTab(
                    group = group,
                    ownerSettings = ownerSettings,
                    onUpdateGroupDetails = onUpdateGroupDetails,
                    onRotateKeyEpoch = onRotateKeyEpoch,
                    onUpdateOwnerSettings = onUpdateOwnerSettings
                )
                1 -> OwnerSlotsTab(
                    memberSlots = memberSlots,
                    authorizedMembers = authorizedMembers,
                    users = users,
                    onSuspendOrRestore = onSuspendOrRestoreMember,
                    onRevokeSessions = onRevokeMemberSessions,
                    onOpenSlotAssign = { editingSlot = it }
                )
                2 -> OwnerCloudTab(
                    sharedAttachments = sharedAttachments,
                    onDeleteCloudAttachment = onDeleteCloudAttachment
                )
                3 -> OwnerLogsTab(auditLogs = auditLogs)
            }
        }
    }

    val slotToEdit = editingSlot
    if (slotToEdit != null) {
        var emailInput by remember(slotToEdit.id) { mutableStateOf(slotToEdit.assignedEmail) }
        var labelInput by remember(slotToEdit.id) { mutableStateOf(slotToEdit.displayLabel) }
        AlertDialog(
            onDismissRequest = { editingSlot = null },
            title = { Text("Configure ${slotToEdit.id}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Assign a verified Google email for this member slot if they sign in with Google in addition to Phone OTP.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = labelInput,
                        onValueChange = { labelInput = it },
                        label = { Text("Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it },
                        label = { Text("Assigned Google Email") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    onAssignSlotEmail(slotToEdit.id, emailInput, labelInput)
                    editingSlot = null
                }) {
                    Text("Save Slot")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingSlot = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun OwnerControlsTab(
    group: Group?,
    ownerSettings: OwnerSettings?,
    onUpdateGroupDetails: (String, String) -> Unit,
    onRotateKeyEpoch: () -> Unit,
    onUpdateOwnerSettings: (Long, Boolean, String, Long, Boolean) -> Unit
) {
    var groupName by remember(group?.name) { mutableStateOf(group?.name ?: "OUR GANG") }
    var announcement by remember(group?.announcement) { mutableStateOf(group?.announcement ?: "") }
    var maxBytes by remember(ownerSettings?.maxAttachmentBytes) {
        mutableLongStateOf(ownerSettings?.maxAttachmentBytes ?: 2_147_483_648L)
    }
    var maintenanceMode by remember(ownerSettings?.maintenanceMode) {
        mutableStateOf(ownerSettings?.maintenanceMode ?: false)
    }
    var maintenanceMsg by remember(ownerSettings?.maintenanceMessage) {
        mutableStateOf(ownerSettings?.maintenanceMessage ?: "")
    }
    var allowLargeVideos by remember(ownerSettings?.allowLargeVideoUploads) {
        mutableStateOf(ownerSettings?.allowLargeVideoUploads ?: true)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("OUR GANG Administration", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = groupName,
                        onValueChange = { groupName = it.take(40) },
                        label = { Text("Group Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = announcement,
                        onValueChange = { announcement = it.take(300) },
                        label = { Text("Pinned Announcement") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { onUpdateGroupDetails(groupName, announcement) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Update Group Details")
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onRotateKeyEpoch,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("rotate_e2ee_key_button")
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Rotate E2EE Group Key (Epoch ${group?.keyEpoch ?: 1})")
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Limits & Maintenance", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    Text("Maximum Attachment Limit", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            104_857_600L to "100MB",
                            536_870_912L to "500MB",
                            1_073_741_824L to "1GB",
                            2_147_483_648L to "2GB"
                        ).forEach { (bytes, label) ->
                            FilterChip(
                                selected = maxBytes == bytes,
                                onClick = { maxBytes = bytes },
                                label = { Text(label) }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Allow Large Video Uploads")
                        Switch(checked = allowLargeVideos, onCheckedChange = { allowLargeVideos = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Maintenance Mode (Lock Sending)")
                        Switch(checked = maintenanceMode, onCheckedChange = { maintenanceMode = it })
                    }
                    if (maintenanceMode) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = maintenanceMsg,
                            onValueChange = { maintenanceMsg = it },
                            label = { Text("Maintenance Banner Message") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            onUpdateOwnerSettings(
                                maxBytes,
                                maintenanceMode,
                                maintenanceMsg,
                                ownerSettings?.autoCacheCleanDays ?: 14L,
                                allowLargeVideos
                            )
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Save Owner Configuration")
                    }
                }
            }
        }
    }
}

@Composable
private fun OwnerSlotsTab(
    memberSlots: List<MemberSlot>,
    authorizedMembers: List<AuthorizedMember>,
    users: List<UserProfile>,
    onSuspendOrRestore: (String, String, Boolean) -> Unit,
    onRevokeSessions: (String, String) -> Unit,
    onOpenSlotAssign: (MemberSlot) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(memberSlots, key = { it.id }) { slot ->
            val authMember = authorizedMembers.firstOrNull { it.slotId == slot.id }
            val profile = users.firstOrNull { it.uid == slot.claimedUid }
            val isSuspended = slot.status == "suspended"

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${slot.displayLabel.ifBlank { slot.id }} (${slot.role.uppercase()})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = profile?.displayName?.let { "User: $it" }
                                    ?: if (slot.claimedUid.isNotBlank()) "Claimed UID: ${slot.claimedUid.take(10)}…" else "Unclaimed allowlisted slot",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (slot.assignedEmail.isNotBlank()) {
                                Text(
                                    text = "Google slot email: ${slot.assignedEmail}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Text(
                                text = "Status: ${slot.status.uppercase()} • Session Epoch ${slot.sessionEpoch}" +
                                    (authMember?.authMethod?.let { " • Auth: $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSuspended) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    if (slot.slotNumber > 1L) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onOpenSlotAssign(slot) },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Slot Email")
                            }
                            if (slot.claimedUid.isNotBlank()) {
                                OutlinedButton(
                                    onClick = { onRevokeSessions(slot.claimedUid, slot.id) },
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Revoke")
                                }
                                Button(
                                    onClick = { onSuspendOrRestore(slot.claimedUid, slot.id, !isSuspended) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSuspended) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                    ),
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text(if (isSuspended) "Restore" else "Suspend")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OwnerCloudTab(
    sharedAttachments: List<AttachmentRecord>,
    onDeleteCloudAttachment: (AttachmentRecord) -> Unit
) {
    val totalCloudBytes = sharedAttachments.sumOf { it.sizeBytes }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Cloud Storage Usage", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${formatBytes(totalCloudBytes)} across ${sharedAttachments.size} file(s)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        items(sharedAttachments, key = { it.id }) { att ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(att.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${formatBytes(att.sizeBytes)} • ${att.uploadStatus} • ${formatTimeShort(att.createdAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onDeleteCloudAttachment(att) }) {
                        Icon(Icons.Default.DeleteForever, contentDescription = "Delete from cloud", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun OwnerLogsTab(auditLogs: List<AuditLog>) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (auditLogs.isEmpty()) {
            item {
                Text(
                    "No audit events or upload errors recorded yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(auditLogs, key = { it.id }) { log ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = log.category,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (log.category == "UPLOAD_ERROR") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = formatTimeShort(log.createdAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(log.summary, style = MaterialTheme.typography.titleSmall)
                        if (log.details.isNotBlank()) {
                            Text(
                                log.details,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
