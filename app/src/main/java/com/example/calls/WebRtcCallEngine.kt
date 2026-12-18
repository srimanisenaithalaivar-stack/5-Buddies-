package com.example.calls

import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

data class WebRtcUiState(
    val connectionState: String = "IDLE",
    val isMuted: Boolean = false,
    val isVideoEnabled: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val hasRemoteVideo: Boolean = false
)

class WebRtcCallEngine(private val appContext: Context) {

    private val eglBase: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var videoCapturer: VideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var localRenderer: SurfaceViewRenderer? = null
    private var remoteRenderer: SurfaceViewRenderer? = null

    private val _state = MutableStateFlow(WebRtcUiState())
    val state = _state.asStateFlow()

    companion object {
        private const val TAG = "WebRtcCallEngine"
    }

    val eglContext: EglBase.Context
        get() = eglBase.eglBaseContext

    private fun ensureFactory() {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    /**
     * Configures STUN + TURN ICE servers. Production deployments should configure dedicated
     * TURN credentials via BuildConfig / remote config for symmetric NAT traversal.
     */
    private fun iceServers(): List<PeerConnection.IceServer> = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:80")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer(),
        PeerConnection.IceServer.builder("turn:openrelay.metered.ca:443?transport=tcp")
            .setUsername("openrelayproject")
            .setPassword("openrelayproject")
            .createIceServer()
    )

    fun attachRenderers(local: SurfaceViewRenderer?, remote: SurfaceViewRenderer?) {
        localRenderer = local
        remoteRenderer = remote
        local?.let { localVideoTrack?.addSink(it) }
        remote?.let { remoteVideoTrack?.addSink(it) }
    }

    fun startPeerConnection(
        enableVideo: Boolean,
        onIceCandidateGenerated: (IceCandidate) -> Unit,
        onConnectionStateChanged: (PeerConnection.IceConnectionState) -> Unit
    ) {
        ensureFactory()
        val f = factory ?: return
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        peerConnection = f.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                val label = newState?.name ?: "UNKNOWN"
                _state.value = _state.value.copy(connectionState = label)
                if (newState != null) onConnectionStateChanged(newState)
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate != null) onIceCandidateGenerated(candidate)
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {
                val track = stream?.videoTracks?.firstOrNull()
                if (track != null) {
                    remoteVideoTrack = track
                    remoteRenderer?.let { track.addSink(it) }
                    _state.value = _state.value.copy(hasRemoteVideo = true)
                }
            }
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dc: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    remoteVideoTrack = track
                    remoteRenderer?.let { track.addSink(it) }
                    _state.value = _state.value.copy(hasRemoteVideo = true)
                }
            }
        })

        // Local Audio
        audioSource = f.createAudioSource(MediaConstraints())
        localAudioTrack = f.createAudioTrack("BUDDIES_AUDIO", audioSource).apply {
            setEnabled(true)
        }
        peerConnection?.addTrack(localAudioTrack, listOf("BUDDIES_STREAM"))

        // Local Video if video call
        if (enableVideo) {
            startLocalVideoTrack(f)
        }
        setSpeakerphone(enableVideo)
        _state.value = _state.value.copy(isVideoEnabled = enableVideo, isMuted = false)
    }

    private fun startLocalVideoTrack(f: PeerConnectionFactory) {
        try {
            val enumerator = Camera2Enumerator(appContext)
            val deviceName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                ?: enumerator.deviceNames.firstOrNull() ?: return
            videoCapturer = enumerator.createCapturer(deviceName, null)
            surfaceTextureHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
            videoSource = f.createVideoSource(videoCapturer!!.isScreencast)
            videoCapturer?.initialize(surfaceTextureHelper, appContext, videoSource!!.capturerObserver)
            videoCapturer?.startCapture(720, 1280, 24)
            localVideoTrack = f.createVideoTrack("BUDDIES_VIDEO", videoSource).apply {
                setEnabled(true)
                localRenderer?.let { addSink(it) }
            }
            peerConnection?.addTrack(localVideoTrack, listOf("BUDDIES_STREAM"))
        } catch (e: Exception) {
            Log.w(TAG, "Camera initialization failed: ${e.message}")
        }
    }

    fun createOffer(onOfferSdp: (String) -> Unit) {
        val pc = peerConnection ?: return
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) {
                    pc.setLocalDescription(simpleSdpObserver(), sdp)
                    onOfferSdp(sdp.description)
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) { Log.e(TAG, "Offer fail: $error") }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    fun handleRemoteOfferAndCreateAnswer(offerSdp: String, onAnswerSdp: (String) -> Unit) {
        val pc = peerConnection ?: return
        val remoteSdp = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                val constraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                }
                pc.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(answer: SessionDescription?) {
                        if (answer != null) {
                            pc.setLocalDescription(simpleSdpObserver(), answer)
                            onAnswerSdp(answer.description)
                        }
                    }
                    override fun onSetSuccess() {}
                    override fun onCreateFailure(error: String?) { Log.e(TAG, "Answer fail: $error") }
                    override fun onSetFailure(error: String?) {}
                }, constraints)
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) { Log.e(TAG, "Set remote offer fail: $error") }
        }, remoteSdp)
    }

    fun applyRemoteAnswer(answerSdp: String) {
        val pc = peerConnection ?: return
        val sdp = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        pc.setRemoteDescription(simpleSdpObserver(), sdp)
    }

    fun addRemoteIceCandidate(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        peerConnection?.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
    }

    fun toggleMute(): Boolean {
        val next = !_state.value.isMuted
        localAudioTrack?.setEnabled(!next)
        _state.value = _state.value.copy(isMuted = next)
        return next
    }

    fun toggleVideo(): Boolean {
        val next = !_state.value.isVideoEnabled
        localVideoTrack?.setEnabled(next)
        _state.value = _state.value.copy(isVideoEnabled = next)
        return next
    }

    fun setSpeakerphone(enabled: Boolean) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = enabled
            _state.value = _state.value.copy(isSpeakerOn = enabled)
        } catch (e: Exception) {
            Log.w(TAG, "AudioManager speaker toggle failed: ${e.message}")
        }
    }

    fun restartIce() {
        createOffer { }
    }

    fun endCall() {
        try { videoCapturer?.stopCapture() } catch (_: Exception) { }
        try { videoCapturer?.dispose() } catch (_: Exception) { }
        videoCapturer = null
        try { surfaceTextureHelper?.dispose() } catch (_: Exception) { }
        surfaceTextureHelper = null
        localVideoTrack = null
        remoteVideoTrack = null
        localAudioTrack = null
        videoSource?.dispose()
        videoSource = null
        audioSource?.dispose()
        audioSource = null
        peerConnection?.close()
        peerConnection?.dispose()
        peerConnection = null
        localRenderer = null
        remoteRenderer = null
        setSpeakerphone(false)
        _state.value = WebRtcUiState()
    }

    private fun simpleSdpObserver() = object : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}
