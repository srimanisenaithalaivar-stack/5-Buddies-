package com.example.media

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class VoiceRecordingState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val elapsedMs: Long = 0L,
    val amplitudes: List<Float> = emptyList(),
    val recordedFile: File? = null,
    val isPreviewPlaying: Boolean = false,
    val previewPositionMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val error: String? = null
)

class VoiceRecorderManager(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var outputFile: File? = null

    private val _state = MutableStateFlow(VoiceRecordingState())
    val state = _state.asStateFlow()

    companion object {
        private const val TAG = "VoiceRecorderManager"
    }

    fun startRecording(scope: CoroutineScope) {
        stopAndReleaseAll()
        try {
            val cacheDir = File(context.cacheDir, "buddies_cache").apply { mkdirs() }
            val file = File(cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            outputFile = file

            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(96_000)
            rec.setAudioSamplingRate(44_100)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec

            _state.value = VoiceRecordingState(
                isRecording = true,
                isPaused = false,
                elapsedMs = 0L,
                amplitudes = emptyList(),
                recordedFile = null
            )

            tickerJob = scope.launch(Dispatchers.Main) {
                while (isActive && _state.value.isRecording) {
                    delay(100L)
                    if (!_state.value.isPaused) {
                        val amp = try {
                            ((recorder?.maxAmplitude ?: 0) / 32767f).coerceIn(0.08f, 1f)
                        } catch (_: Exception) {
                            0.1f
                        }
                        _state.update { curr ->
                            curr.copy(
                                elapsedMs = curr.elapsedMs + 100L,
                                amplitudes = (curr.amplitudes + amp).takeLast(48)
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            _state.update { it.copy(error = e.localizedMessage ?: "Microphone recording failed") }
            stopAndReleaseAll()
        }
    }

    fun pauseRecording() {
        try {
            recorder?.pause()
            _state.update { it.copy(isPaused = true) }
        } catch (e: Exception) {
            Log.w(TAG, "Pause failed: ${e.message}")
        }
    }

    fun resumeRecording() {
        try {
            recorder?.resume()
            _state.update { it.copy(isPaused = false) }
        } catch (e: Exception) {
            Log.w(TAG, "Resume failed: ${e.message}")
        }
    }

    fun finishForPreview() {
        tickerJob?.cancel()
        tickerJob = null
        try {
            recorder?.stop()
        } catch (_: Exception) { }
        try {
            recorder?.release()
        } catch (_: Exception) { }
        recorder = null
        _state.update { it.copy(isRecording = false, isPaused = false, recordedFile = outputFile) }
    }

    fun cancelRecording() {
        stopAndReleaseAll()
        outputFile?.delete()
        outputFile = null
        _state.value = VoiceRecordingState()
    }

    fun togglePreviewPlayback(scope: CoroutineScope) {
        val file = _state.value.recordedFile ?: return
        if (_state.value.isPreviewPlaying) {
            player?.pause()
            _state.update { it.copy(isPreviewPlaying = false) }
        } else {
            try {
                if (player == null) {
                    player = MediaPlayer().apply {
                        setDataSource(context, Uri.fromFile(file))
                        prepare()
                        setOnCompletionListener {
                            _state.update { it.copy(isPreviewPlaying = false, previewPositionMs = 0L) }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    player?.playbackParams = player!!.playbackParams.setSpeed(_state.value.playbackSpeed)
                }
                player?.start()
                _state.update { it.copy(isPreviewPlaying = true) }
                scope.launch(Dispatchers.Main) {
                    while (_state.value.isPreviewPlaying && player != null) {
                        val pos = try { player?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
                        _state.update { it.copy(previewPositionMs = pos) }
                        delay(100L)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Preview playback failed", e)
            }
        }
    }

    fun cyclePlaybackSpeed() {
        val next = when (_state.value.playbackSpeed) {
            1.0f -> 1.5f
            1.5f -> 2.0f
            else -> 1.0f
        }
        _state.update { it.copy(playbackSpeed = next) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                if (_state.value.isPreviewPlaying) {
                    player?.playbackParams = player!!.playbackParams.setSpeed(next)
                }
            } catch (_: Exception) { }
        }
    }

    fun consumeRecordedFile(): Pair<File, Long>? {
        val file = _state.value.recordedFile ?: outputFile ?: return null
        val duration = _state.value.elapsedMs
        player?.release()
        player = null
        outputFile = null
        _state.value = VoiceRecordingState()
        return file to duration
    }

    fun stopAndReleaseAll() {
        tickerJob?.cancel()
        tickerJob = null
        try { recorder?.stop() } catch (_: Exception) { }
        try { recorder?.release() } catch (_: Exception) { }
        recorder = null
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
    }
}
