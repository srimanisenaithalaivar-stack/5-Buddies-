package com.example.ui.calls

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.calls.WebRtcCallEngine
import com.example.calls.WebRtcUiState
import com.example.model.CallSession
import com.example.model.CallStatus
import com.example.model.CallType
import com.example.ui.components.OurGangAvatar
import com.example.ui.components.formatDuration
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

@Composable
fun CallScreen(
    currentUserId: String,
    session: CallSession?,
    webRtcState: WebRtcUiState,
    webRtcEngine: WebRtcCallEngine,
    callDurationSec: Long,
    onAcceptCall: (CallSession) -> Unit,
    onDeclineCall: (String) -> Unit,
    onEndCall: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isVideoCall = session?.callType == CallType.VIDEO_1TO1.name || session?.callType == CallType.VIDEO_GROUP.name
    val requiredPerms = remember(isVideoCall) {
        if (isVideoCall) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
    }

    var permsGranted by remember {
        mutableStateOf(
            requiredPerms.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permsGranted = result.values.all { it }
    }

    LaunchedEffect(Unit) {
        if (!permsGranted) {
            permLauncher.launch(requiredPerms)
        }
    }

    LaunchedEffect(session?.status) {
        if (session != null && (session.status == CallStatus.ENDED.name || session.status == CallStatus.DECLINED.name)) {
            onBack()
        }
    }

    var localRenderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    var remoteRenderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    DisposableEffect(localRenderer, remoteRenderer) {
        if (localRenderer != null || remoteRenderer != null) {
            webRtcEngine.attachRenderers(localRenderer, remoteRenderer)
        }
        onDispose {
            localRenderer?.release()
            remoteRenderer?.release()
        }
    }

    Scaffold(
        containerColor = Color(0xFF070A09),
        contentWindowInsets = WindowInsets.safeDrawing
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (isVideoCall && permsGranted) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceViewRenderer(ctx).apply {
                            init(webRtcEngine.eglContext, null)
                            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                            setEnableHardwareScaler(true)
                            remoteRenderer = this
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .size(width = 110.dp, height = 160.dp)
                ) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceViewRenderer(ctx).apply {
                                init(webRtcEngine.eglContext, null)
                                setMirror(true)
                                setZOrderMediaOverlay(true)
                                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                                localRenderer = this
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(24.dp))
                    if (!isVideoCall || !webRtcState.hasRemoteVideo) {
                        OurGangAvatar(size = 96.dp)
                        Spacer(Modifier.height(16.dp))
                    }
                    Text(
                        text = session?.callerName?.ifBlank { "OUR GANG" } ?: "OUR GANG Call",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White
                    )
                    Spacer(Modifier.height(6.dp))
                    val statusLabel = when {
                        !permsGranted -> "Microphone/Camera permission required"
                        session?.status == CallStatus.RINGING.name && session.callerId != currentUserId -> "Incoming encrypted call..."
                        callDurationSec > 0L -> formatDuration(callDurationSec * 1000L)
                        else -> "WebRTC • ${webRtcState.connectionState}"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                if (session != null && session.status == CallStatus.RINGING.name && session.callerId != currentUserId) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Button(
                            onClick = {
                                onDeclineCall(session.id)
                                onBack()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .height(54.dp)
                                .testTag("decline_call_button")
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Decline")
                        }
                        Button(
                            onClick = {
                                if (!permsGranted) permLauncher.launch(requiredPerms)
                                else onAcceptCall(session)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .height(54.dp)
                                .testTag("accept_call_button")
                        ) {
                            Icon(Icons.Default.Call, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Accept")
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = Color(0xFF141B18).copy(alpha = 0.92f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { webRtcEngine.toggleMute() },
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(if (webRtcState.isMuted) Color.White else Color(0xFF23302A))
                                    .testTag("call_mute_button")
                            ) {
                                Icon(
                                    imageVector = if (webRtcState.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = "Toggle mute",
                                    tint = if (webRtcState.isMuted) Color.Black else Color.White
                                )
                            }

                            IconButton(
                                onClick = { webRtcEngine.setSpeakerphone(!webRtcState.isSpeakerOn) },
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(if (webRtcState.isSpeakerOn) Color.White else Color(0xFF23302A))
                                    .testTag("call_speaker_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VolumeUp,
                                    contentDescription = "Toggle speakerphone",
                                    tint = if (webRtcState.isSpeakerOn) Color.Black else Color.White
                                )
                            }

                            if (isVideoCall) {
                                IconButton(
                                    onClick = { webRtcEngine.toggleVideo() },
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(if (!webRtcState.isVideoEnabled) Color.White else Color(0xFF23302A))
                                        .testTag("call_video_toggle_button")
                                ) {
                                    Icon(
                                        imageVector = if (webRtcState.isVideoEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                        contentDescription = "Toggle video",
                                        tint = if (!webRtcState.isVideoEnabled) Color.Black else Color.White
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    onEndCall()
                                    onBack()
                                },
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                                    .testTag("call_end_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CallEnd,
                                    contentDescription = "End call",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
