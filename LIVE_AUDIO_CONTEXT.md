# Live Audio Context — implementation notes

This branch adds the first isolated Android playback-audio capture component for user-consented video/media understanding.

## What it can do
- Android 10+ AudioPlaybackCapture can capture eligible media/game playback after the user grants a fresh MediaProjection session.
- Captured mono PCM16 frames are emitted through a callback for the existing live transcription/AI pipeline.
- Capture stops when the user stops the session or Android revokes the MediaProjection token.
- The component does not save audio to disk.

## Important platform boundaries
- Apps can opt out of playback capture. DRM-protected streams and some players may therefore produce silence or no frames.
- Android does not grant ordinary third-party apps access to cellular or WhatsApp call downlink audio. The app must not attempt hidden call recording or bypass OS restrictions.
- For calls, the supported fallback is a clearly indicated, user-started microphone session. It may hear the user's nearby environment; it is not guaranteed to isolate the other caller.
- Sending a reply is a separate action. The agent must show the exact message and recipient and require explicit confirmation before sending. Listening permission is not send permission.

## Integration still required
PlaybackAudioCapture is intentionally isolated and not yet wired into the live Gemini session UI. The next integration step is to add an explicit Listen to media control that requests MediaProjection consent, routes PCM into the live transcription path, shows a persistent capture indicator, and provides a one-tap stop control. Do not auto-start on app launch or when YouTube/WhatsApp opens.

## Device validation
Test on Android 14 / Funtouch OS 14 with:
1. YouTube non-DRM video: expect audio only if YouTube's playback policy permits capture.
2. A local media player configured to allow capture: expect PCM frames.
3. A player that disallows capture: expect SOURCE_BLOCKED or silence, with a user-facing explanation.
4. Revoke projection from system UI: capture must stop immediately.
5. Start and stop repeatedly: no leaked AudioRecord or MediaProjection callbacks.
