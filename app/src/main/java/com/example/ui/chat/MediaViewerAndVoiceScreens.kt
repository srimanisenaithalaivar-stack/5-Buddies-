package com.example.ui.chat

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.remote.ActiveTransferState
import com.example.media.VoiceRecorderManager
import com.example.media.VoiceRecordingState
import com.example.model.MessageType
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaViewerScreen(
    attachmentId: String,
    fileName: String,
    mimeType: String,
    fileSize: Long,
    senderName: String,
    localPath: String,
    storagePath: String,
    sha256: String,
    category: String,
    activeTransfer: ActiveTransferState?,
    resolvedLocalPath: String?,
    onStartDownload: () -> Unit,
    onExportToUri: (String, Uri) -> Unit = { _, _ -> },
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val effectivePath = listOfNotNull(resolvedLocalPath, localPath.takeIf { it.isNotBlank() })
        .firstOrNull { File(it).exists() }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeType.ifBlank { "*/*" })
    ) { destinationUri ->
        if (destinationUri != null && effectivePath != null) {
            onExportToUri(effectivePath, destinationUri)
        }
    }

    LaunchedEffect(attachmentId, effectivePath) {
        if (effectivePath == null && storagePath.isNotBlank() && activeTransfer == null) {
            onStartDownload()
        }
    }

    Scaffold(
        containerColor = Color.Black,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.8f),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("media_viewer_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        Text(
                            "$senderName • ${formatBytes(fileSize)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.7f)
                        )
                    }
                },
                actions = {
                    if (effectivePath != null) {
                        IconButton(
                            onClick = { exportLauncher.launch(fileName.ifBlank { "attachment" }) },
                            modifier = Modifier.testTag("media_viewer_export")
                        ) {
                            Icon(Icons.Default.Save, contentDescription = "Save a copy")
                        }
                        IconButton(
                            onClick = {
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    File(effectivePath)
                                )
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeType.ifBlank { "*/*" }
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(share, "Share $fileName"))
                            },
                            modifier = Modifier.testTag("media_viewer_share")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share media")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center
        ) {
            if (effectivePath == null) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val isFailed = activeTransfer?.status == "FAILED" || activeTransfer?.status == "CANCELLED"
                        val isRunning = activeTransfer?.status == "RUNNING" || activeTransfer?.status == "PAUSED"
                        if (isFailed) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(40.dp)
                            )
                        } else if (isRunning) {
                            CircularProgressIndicator()
                        } else {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(fileName, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        when {
                            isFailed -> {
                                Text(
                                    activeTransfer?.errorMessage?.ifBlank { "Download failed." }
                                        ?: "Download failed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = onStartDownload,
                                    modifier = Modifier.testTag("media_viewer_retry")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Retry Download")
                                }
                            }
                            isRunning && activeTransfer != null -> {
                                Text(
                                    "${activeTransfer.progressPercent}% of ${formatBytes(activeTransfer.totalBytes)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(Modifier.height(8.dp))
                                LinearProgressIndicator(
                                    progress = { activeTransfer.progressPercent / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            else -> {
                                Button(
                                    onClick = onStartDownload,
                                    modifier = Modifier.testTag("media_viewer_download")
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Download (${formatBytes(fileSize)})")
                                }
                            }
                        }
                    }
                }
            } else {
                val file = remember(effectivePath) { File(effectivePath) }
                val msgType = MessageType.safeValueOf(category)
                when {
                    msgType == MessageType.IMAGE || mimeType.startsWith("image/") -> {
                        ZoomableImageViewer(file)
                    }
                    msgType == MessageType.VIDEO || mimeType.startsWith("video/") ||
                        msgType == MessageType.AUDIO || msgType == MessageType.VOICE ||
                        mimeType.startsWith("audio/") -> {
                        Media3PlayerViewer(file)
                    }
                    mimeType == "application/pdf" || fileName.lowercase().endsWith(".pdf") -> {
                        PdfDocumentViewer(file = file, onOpenExternal = { openFileExternally(context, file, mimeType) })
                    }
                    else -> {
                        GenericDocumentViewer(
                            fileName = fileName,
                            mimeType = mimeType,
                            fileSize = fileSize,
                            onOpenExternal = { openFileExternally(context, file, mimeType) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImageViewer(file: File) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    AsyncImage(
        model = file,
        contentDescription = file.name,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 4f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
            }
            .graphicsLayer(
                scaleX = scale,
                scaleY = scale,
                translationX = offset.x,
                translationY = offset.y
            )
    )
}

@Composable
private fun Media3PlayerViewer(file: File) {
    val context = LocalContext.current
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun PdfDocumentViewer(file: File, onOpenExternal: () -> Unit) {
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(file.absolutePath, pageIndex) {
        withContext(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { renderer ->
                        pageCount = renderer.pageCount
                        if (renderer.pageCount > 0) {
                            val clamped = pageIndex.coerceIn(0, renderer.pageCount - 1)
                            renderer.openPage(clamped).use { page ->
                                val bmp = Bitmap.createBitmap(
                                    (page.width * 2).coerceAtMost(2000),
                                    (page.height * 2).coerceAtMost(2800),
                                    Bitmap.Config.ARGB_8888
                                )
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmap = bmp
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                bitmap = null
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "PDF page ${pageIndex + 1}",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = { if (pageIndex > 0) pageIndex-- },
                    enabled = pageIndex > 0
                ) { Text("Prev") }
                Text(
                    "Page ${pageIndex + 1} / ${pageCount.coerceAtLeast(1)}",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium
                )
                FilledTonalButton(
                    onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                    enabled = pageIndex < pageCount - 1
                ) { Text("Next") }
            }
        } else {
            GenericDocumentViewer(file.name, "application/pdf", file.length(), onOpenExternal)
        }
    }
}

@Composable
private fun GenericDocumentViewer(
    fileName: String,
    mimeType: String,
    fileSize: Long,
    onOpenExternal: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.padding(24.dp)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(fileName, style = MaterialTheme.typography.titleMedium)
            Text(
                "$mimeType • ${formatBytes(fileSize)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(18.dp))
            Button(onClick = onOpenExternal, modifier = Modifier.height(48.dp)) {
                Icon(Icons.Default.OpenInNew, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Open Document")
            }
        }
    }
}

private fun openFileExternally(context: android.content.Context, file: File, mimeType: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Open ${file.name}"))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceRecorderScreen(
    recorderManager: VoiceRecorderManager,
    voiceState: VoiceRecordingState,
    onSendVoice: () -> Unit,
    onCancelAndBack: () -> Unit
) {
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        if (!voiceState.isRecording && voiceState.recordedFile == null) {
            recorderManager.startRecording(scope)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Voice Message") },
                navigationIcon = {
                    IconButton(onClick = {
                        recorderManager.cancelRecording()
                        onCancelAndBack()
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel recording")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = formatDuration(voiceState.elapsedMs),
                        style = MaterialTheme.typography.displaySmall
                    )
                    Text(
                        text = when {
                            voiceState.isRecording && voiceState.isPaused -> "Paused"
                            voiceState.isRecording -> "Recording..."
                            voiceState.recordedFile != null -> "Ready to preview or send"
                            else -> "Idle"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )

                    Spacer(Modifier.height(20.dp))
                    val barColor = MaterialTheme.colorScheme.primary
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                    ) {
                        val amps = voiceState.amplitudes.ifEmpty { listOf(0.15f, 0.25f, 0.18f, 0.35f) }
                        val barWidth = (size.width / 48f).coerceAtLeast(4f)
                        val gap = 3f
                        amps.takeLast(36).forEachIndexed { idx, amp ->
                            val x = idx * (barWidth + gap)
                            val h = (amp * size.height).coerceAtLeast(8f)
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(x, (size.height - h) / 2f),
                                size = Size(barWidth, h),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                    if (voiceState.isRecording) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(
                                onClick = {
                                    if (voiceState.isPaused) recorderManager.resumeRecording()
                                    else recorderManager.pauseRecording()
                                },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (voiceState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = null
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (voiceState.isPaused) "Resume" else "Pause")
                            }
                            Button(
                                onClick = { recorderManager.finishForPreview() },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("stop_voice_preview_button")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Preview")
                            }
                        }
                    } else if (voiceState.recordedFile != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilledTonalButton(
                                onClick = { recorderManager.togglePreviewPlayback(scope) },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Icon(
                                    imageVector = if (voiceState.isPreviewPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = null
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (voiceState.isPreviewPlaying) "Pause" else "Play")
                            }
                            OutlinedButton(
                                onClick = { recorderManager.cyclePlaybackSpeed() },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("${voiceState.playbackSpeed}x")
                            }
                            Button(
                                onClick = {
                                    onSendVoice()
                                    onCancelAndBack()
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("send_voice_note_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Send")
                            }
                        }
                    }
                }
            }
        }
    }
}
