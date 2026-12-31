package ai.skydive.agent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * User-consented playback-audio capture for media/video understanding.
 * This does not capture cellular or VoIP call downlink audio; Android restricts
 * call audio to privileged/system components. Call listening must use the
 * separately user-started microphone mode with a visible recording indicator.
 *
 * The caller must obtain a fresh MediaProjection token from the system consent
 * dialog. Never persist or silently reuse a projection token.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class PlaybackAudioCapture(
    private val projection: MediaProjection,
    private val onPcmFrame: (ByteArray) -> Unit,
    private val onStatus: (Status) -> Unit = {}
) {
    enum class Status { STARTED, STOPPED, SOURCE_BLOCKED, ERROR }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_BYTES = 640
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var readJob: Job? = null
    private var projectionCallback: MediaProjection.Callback? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        return try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
                .addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                running.set(false)
                onStatus(Status.ERROR)
                return false
            }
            val audioRecord = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer, FRAME_BYTES * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                running.set(false)
                onStatus(Status.SOURCE_BLOCKED)
                return false
            }
            record = audioRecord
            val callback = object : MediaProjection.Callback() {
                override fun onStop() = stop()
            }
            projectionCallback = callback
            projection.registerCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
            audioRecord.startRecording()
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                stop()
                onStatus(Status.SOURCE_BLOCKED)
                return false
            }
            readJob = scope.launch {
                // AudioRecord may legally return fewer bytes than requested. Accumulate
                // partial reads so Gemini receives stable 20 ms PCM packets, not jittery fragments.
                val readBuffer = ByteArray(FRAME_BYTES * 2)
                val frameBuffer = ByteArray(FRAME_BYTES)
                var frameFill = 0
                while (isActive && running.get()) {
                    val count = audioRecord.read(readBuffer, 0, readBuffer.size, AudioRecord.READ_BLOCKING)
                    if (count > 0 && running.get()) {
                        var offset = 0
                        while (offset < count && running.get()) {
                            val copyCount = minOf(FRAME_BYTES - frameFill, count - offset)
                            readBuffer.copyInto(frameBuffer, frameFill, offset, offset + copyCount)
                            frameFill += copyCount
                            offset += copyCount
                            if (frameFill == FRAME_BYTES) {
                                onPcmFrame(frameBuffer.copyOf())
                                frameFill = 0
                            }
                        }
                    } else if (count < 0) {
                        onStatus(Status.SOURCE_BLOCKED)
                        stop()
                        break
                    }
                }
                // Deliberately discard a trailing partial frame on stop; never emit malformed PCM.
            }
            onStatus(Status.STARTED)
            true
        } catch (_: SecurityException) {
            stop()
            onStatus(Status.SOURCE_BLOCKED)
            false
        } catch (_: Throwable) {
            stop()
            onStatus(Status.ERROR)
            false
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        readJob?.cancel()
        readJob = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        projectionCallback?.let { runCatching { projection.unregisterCallback(it) } }
        projectionCallback = null
        onStatus(Status.STOPPED)
    }

    fun close() {
        stop()
        scope.cancel()
    }
}
