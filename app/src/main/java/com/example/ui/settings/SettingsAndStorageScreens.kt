package com.example.ui.settings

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.LocalMediaEntity
import com.example.data.local.StorageBreakdown
import com.example.data.local.UserPreferences
import com.example.model.UserProfile
import com.example.ui.components.MemberAvatar
import com.example.ui.components.formatBytes
import com.example.ui.theme.ThemePreference

@Composable
fun SettingsTabContent(
    currentUserId: String,
    isOwner: Boolean,
    me: UserProfile?,
    preferences: UserPreferences,
    storageBreakdown: StorageBreakdown,
    onOpenStorageManagement: () -> Unit,
    onOpenOwnerDashboard: () -> Unit,
    onUpdateProfilePreferences: (String, String, String, Boolean, Boolean) -> Unit,
    onSetTheme: (ThemePreference) -> Unit,
    onExportKeyBackup: (String) -> Unit,
    onSignOut: () -> Unit
) {
    var displayName by remember(me?.displayName) { mutableStateOf(me?.displayName ?: "") }
    var about by remember(me?.about) { mutableStateOf(me?.about ?: "In OUR GANG") }
    var lastSeenPrivacy by remember(me?.lastSeenPrivacy) { mutableStateOf(me?.lastSeenPrivacy ?: "EVERYONE") }
    var readReceipts by remember(me?.readReceiptsEnabled) { mutableStateOf(me?.readReceiptsEnabled ?: true) }
    var notificationsMuted by remember(me?.notificationsMuted) { mutableStateOf(me?.notificationsMuted ?: false) }

    var showBackupDialog by remember { mutableStateOf(false) }
    var backupPassphrase by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .widthIn(max = 640.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Profile Card
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MemberAvatar(
                            name = displayName.ifBlank { me?.displayName ?: "Buddy" },
                            photoUrl = me?.photoUrl ?: "",
                            online = true,
                            size = 56.dp
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = me?.displayName?.ifBlank { "Member" } ?: "My Profile",
                                style = MaterialTheme.typography.titleLarge
                            )
                            Text(
                                text = if (isOwner) "Member 1 • Permanent Owner" else "Verified OUR GANG Member",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it.take(60) },
                        label = { Text("Display Name") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_name_input")
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = about,
                        onValueChange = { about = it.take(200) },
                        label = { Text("About / Status") },
                        maxLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_about_input")
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            onUpdateProfilePreferences(
                                displayName,
                                about,
                                lastSeenPrivacy,
                                readReceipts,
                                notificationsMuted
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("save_profile_settings_button")
                    ) {
                        Text("Save Profile & Privacy")
                    }
                }
            }
        }

        // Owner Shortcut
        if (isOwner) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.AdminPanelSettings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Owner Control Center", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Manage 5 member slots, limits, cloud files, and security logs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onOpenOwnerDashboard,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("settings_owner_dashboard_button")
                        ) {
                            Text("Open")
                        }
                    }
                }
            }
        }

        // Privacy & Security
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Privacy & Encryption", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(14.dp))

                    Text("Last Seen Visibility", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = lastSeenPrivacy == "EVERYONE",
                            onClick = {
                                lastSeenPrivacy = "EVERYONE"
                                onUpdateProfilePreferences(displayName, about, "EVERYONE", readReceipts, notificationsMuted)
                            },
                            label = { Text("OUR GANG") }
                        )
                        FilterChip(
                            selected = lastSeenPrivacy == "HIDDEN",
                            onClick = {
                                lastSeenPrivacy = "HIDDEN"
                                onUpdateProfilePreferences(displayName, about, "HIDDEN", readReceipts, notificationsMuted)
                            },
                            label = { Text("Hidden") }
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Read Receipts", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Show blue checkmarks when you read messages",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = readReceipts,
                            onCheckedChange = {
                                readReceipts = it
                                onUpdateProfilePreferences(displayName, about, lastSeenPrivacy, it, notificationsMuted)
                            }
                        )
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Mute Notifications", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Silence push alerts for OUR GANG",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = notificationsMuted,
                            onCheckedChange = {
                                notificationsMuted = it
                                onUpdateProfilePreferences(displayName, about, lastSeenPrivacy, readReceipts, it)
                            }
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                    Text("Your E2EE Key Fingerprint", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = me?.keyFingerprint?.ifBlank { "Initialized locally" } ?: "Initialized locally",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { showBackupDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("export_key_backup_button")
                    ) {
                        Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Back Up Encrypted Keys")
                    }
                }
            }
        }

        // Theme & Appearance
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemePreference.entries.forEach { option ->
                            FilterChip(
                                selected = preferences.themePreference == option,
                                onClick = { onSetTheme(option) },
                                label = { Text(option.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }
            }
        }

        // Storage & Data
        item {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Storage & Downloads", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Using ${formatBytes(storageBreakdown.totalBuddiesBytes)} locally • ${formatBytes(storageBreakdown.availablePhoneBytes)} free",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onOpenStorageManagement,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("open_storage_management_button")
                    ) {
                        Text("Manage")
                    }
                }
            }
        }

        // Sign Out
        item {
            OutlinedButton(
                onClick = onSignOut,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("settings_signout_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Sign Out")
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("Encrypt Key Backup") },
            text = {
                Column {
                    Text(
                        "Choose a strong passphrase (min 8 characters) to protect your E2EE recovery backup in your private vault.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = backupPassphrase,
                        onValueChange = { backupPassphrase = it },
                        label = { Text("Recovery passphrase") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onExportKeyBackup(backupPassphrase)
                        backupPassphrase = ""
                        showBackupDialog = false
                    },
                    enabled = backupPassphrase.length >= 8
                ) {
                    Text("Save Backup")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageManagementScreen(
    storageBreakdown: StorageBreakdown,
    localMedia: List<LocalMediaEntity>,
    autoCleanDays: Int,
    onRefresh: () -> Unit,
    onClearCache: () -> Unit,
    onDeleteItem: (LocalMediaEntity) -> Unit,
    onDeleteCategory: (String) -> Unit,
    onSetAutoCleanDays: (Int) -> Unit,
    onBack: () -> Unit
) {
    LaunchedEffect(Unit) { onRefresh() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Storage Management") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("storage_back_button")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Text("Phone Storage Summary", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        val usedPhone = (storageBreakdown.totalPhoneBytes - storageBreakdown.availablePhoneBytes).coerceAtLeast(0L)
                        val ratio = if (storageBreakdown.totalPhoneBytes > 0L) {
                            (usedPhone.toFloat() / storageBreakdown.totalPhoneBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "BUDDIES: ${formatBytes(storageBreakdown.totalBuddiesBytes)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "${formatBytes(storageBreakdown.availablePhoneBytes)} free",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Category Breakdown", style = MaterialTheme.typography.titleMedium)
                        StorageCategoryRow("Photos", storageBreakdown.imagesBytes) { onDeleteCategory("IMAGE") }
                        StorageCategoryRow("Videos", storageBreakdown.videosBytes) { onDeleteCategory("VIDEO") }
                        StorageCategoryRow("Documents", storageBreakdown.documentsBytes) { onDeleteCategory("DOCUMENT") }
                        StorageCategoryRow("Voice & Audio", storageBreakdown.audioBytes) { onDeleteCategory("AUDIO") }

                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Temporary Cache", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    formatBytes(storageBreakdown.cacheBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = onClearCache,
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("clear_cache_button")
                            ) {
                                Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Clear Cache")
                            }
                        }

                        HorizontalDivider()
                        Text("Auto-clean Old Cache", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "Off", 7 to "7d", 14 to "14d", 30 to "30d").forEach { (days, label) ->
                                FilterChip(
                                    selected = autoCleanDays == days,
                                    onClick = { onSetAutoCleanDays(days) },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Downloaded Files on Phone (${localMedia.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (localMedia.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No downloaded attachments stored on this device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(18.dp)
                        )
                    }
                }
            } else {
                items(localMedia, key = { it.attachmentId }) { item ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.fileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${item.category} • ${formatBytes(item.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { onDeleteItem(item) },
                                modifier = Modifier.testTag("delete_local_${item.attachmentId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Delete local file",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageCategoryRow(
    title: String,
    bytes: Long,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                formatBytes(bytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(
            onClick = onDelete,
            enabled = bytes > 0L,
            modifier = Modifier.height(48.dp)
        ) {
            Text("Delete Local", color = if (bytes > 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
