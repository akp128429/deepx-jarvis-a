package ai.skydive.agent.voice

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns one user-consented Android media-playback capture session.
 *
 * The Activity must launch MediaProjectionManager.createScreenCaptureIntent()
 * and pass its successful result here. This class never launches consent UI,
 * persists a projection token, or starts a microphone/live session.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class PlaybackAudioCaptureController(
    context: Context,
    private val voiceEngine: VoiceAssistantEngine,
    private val onStateChanged: (State) -> Unit = {}
) : AutoCloseable {

    enum class State { IDLE, STARTING, CAPTURING, SOURCE_BLOCKED, ERROR }

    private val appContext = context.applicationContext
    private val projectionManager =
        appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private val mutableState = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = mutableState.asStateFlow()

    private val lock = Any()
    private fun updateState(next: State) {
        mutableState.value = next
        runCatching { onStateChanged(next) }
    }
    private var projection: MediaProjection? = null
    private var capture: PlaybackAudioCapture? = null

    /** Starts only after the system consent Activity returns RESULT_OK. */
    fun start(resultCode: Int, resultData: Intent?): Boolean = synchronized(lock) {
        if (capture != null || resultCode != Activity.RESULT_OK || resultData == null) return false
        if (!voiceEngine.isContinuousSessionActive()) {
            updateState(State.ERROR)
            return false
        }

        updateState(State.STARTING)
        try {
            val newProjection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: run {
                    mutableState.value = State.ERROR
                    return false
                }
            projection = newProjection
            val newCapture = PlaybackAudioCapture(
                projection = newProjection,
                onPcmFrame = { frame ->
                    // The engine accepts frames only while its consented live session is active.
                    voiceEngine.sendPlaybackPcmFrame(frame)
                },
                onStatus = { status ->
                    updateState(when (status) {
                        PlaybackAudioCapture.Status.STARTED -> State.CAPTURING
                        PlaybackAudioCapture.Status.SOURCE_BLOCKED -> State.SOURCE_BLOCKED
                        PlaybackAudioCapture.Status.ERROR -> State.ERROR
                        PlaybackAudioCapture.Status.STOPPED -> State.IDLE
                    })
                    if (status == PlaybackAudioCapture.Status.STOPPED) {
                        synchronized(lock) {
                            capture = null
                            projection = null
                        }
                    }
                }
            )
            capture = newCapture
            if (newCapture.start()) true else {
                capture = null
                projection = null
                runCatching { newCapture.close() }
                runCatching { newProjection.stop() }
                false
            }
        } catch (_: SecurityException) {
            capture = null
            projection?.let { runCatching { it.stop() } }
            projection = null
            mutableState.value = State.ERROR
            false
        } catch (_: Throwable) {
            capture = null
            projection?.let { runCatching { it.stop() } }
            projection = null
            mutableState.value = State.ERROR
            false
        }
    }

    /** Stops capture and invalidates the projection token; safe to call repeatedly. */
    fun stop() {
        val oldCapture: PlaybackAudioCapture?
        val oldProjection: MediaProjection?
        synchronized(lock) {
            oldCapture = capture
            oldProjection = projection
            capture = null
            projection = null
            updateState(State.IDLE)
        }
        runCatching { oldCapture?.close() }
        runCatching { oldProjection?.stop() }
    }

    override fun close() = stop()
}
