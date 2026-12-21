package com.nitro.swiftkeywhisper.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.SpeechRecognizer;
import android.util.Log;

import com.nitro.swiftkeywhisper.config.ConfigManager;
import com.nitro.swiftkeywhisper.network.WhisperClient;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class AudioRecorderManager {
    private static final String TAG = "SwiftKeyWhisperAudio";
    private static final int SAMPLE_RATE = 16000;
    private static final int CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO;
    private static final int AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT;

    // Safety timeout: 10 minutes matching SwiftKey native SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS
    private static final long MAX_SESSION_TIMEOUT_MS = 600000L;

    private static AudioRecorderManager instance;
    private AudioRecord audioRecord;
    private volatile boolean isRecording = false;
    private final AtomicBoolean isSpeechActive = new AtomicBoolean(false);
    private final AtomicBoolean isSwiftKeySpeaking = new AtomicBoolean(false);
    private final AtomicBoolean hasPendingSpeechOnset = new AtomicBoolean(false);
    private final AtomicInteger sessionEpoch = new AtomicInteger(0);
    private final AtomicInteger utteranceEpoch = new AtomicInteger(0);
    private final AtomicInteger inFlightSegments = new AtomicInteger(0);
    private volatile boolean isAwaitingDrain = false;

    // Max time the session stays open after stop while segments are still in flight. Sized to hold
    // one stalled attempt (WhisperClient.READ_TIMEOUT_MS) + first backoff + a cold-connection retry.
    static final long DRAIN_WATCHDOG_MS = 8000L;

    private static final int DIAG_WAV_KEEP = 5;
    private volatile DiagnosticWavStore diagStore;

    // Segment requests run in parallel; this releases their text in the order it was spoken.
    private final SegmentSequencer sequencer = new SegmentSequencer(this::emitSegmentText);
    private final SessionClipboard clipboard = new SessionClipboard(this::copyToSystemClipboard);
    private static volatile boolean inputFieldSensitive = false;

    // Live preview from the device recognizer (null when off/unsupported); Whisper stays the final text.
    private volatile NativePreviewEngine preview;
    private volatile String lastShownPreview;
    private final java.util.Map<Integer, String> nativeFallbacks = new java.util.concurrent.ConcurrentHashMap<>();

    private final Object pcmLock = new Object();
    private ByteArrayOutputStream currentSentencePcm;

    private Thread recordingThread;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable sessionTimeoutRunnable;
    private Runnable autoStopRunnable;

    private final ExecutorService segmentExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService partialScheduler = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> partialTaskFuture;

    // VAD-Guided Streaming Parameters
    private static final int MIN_PARTIAL_AUDIO_BYTES = 16000; // 500ms at 16kHz 16-bit mono
    private static final int MIN_SPEECH_DELTA_BYTES = 3200;   // 100ms new audio since last partial
    private static final long PARTIAL_IN_FLIGHT_TIMEOUT_MS = 3000L;

    private final AtomicBoolean isPartialInFlight = new AtomicBoolean(false);
    private final AtomicBoolean hasPendingBoundary = new AtomicBoolean(false);
    private final AtomicInteger partialSequenceGenerator = new AtomicInteger(0);
    private volatile int lastDeliveredSequenceId = 0;
    private volatile int lastPartialAudioBytes = 0;
    private volatile long lastPartialDispatchTimeMs = 0L;
    private final Object sequenceFenceLock = new Object();

    private RecognitionListener currentListener;
    private ConfigManager currentConfig;
    private String currentLanguage;
    private VoiceActivityDetector vad;
    private Context appContext;
    private final AudioEffectsHelper effectsHelper = new AudioEffectsHelper();

    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private final AudioManager.OnAudioFocusChangeListener focusChangeListener = focusChange -> {
        Log.d(TAG, "onAudioFocusChange: " + focusChange);
    };

    private synchronized void requestMediaAudioFocus() {
        if (currentConfig != null && !currentConfig.isAudioDuckingEnabled()) {
            return;
        }
        if (appContext == null) {
            return;
        }
        try {
            if (audioManager == null) {
                audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
            }
            if (audioManager == null) {
                return;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes playbackAttributes = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();

                audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(playbackAttributes)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(focusChangeListener)
                        .build();

                int res = audioManager.requestAudioFocus(audioFocusRequest);
                Log.i(TAG, "Audio focus requested (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, API 26+): result=" + res);
            } else {
                int res = audioManager.requestAudioFocus(
                        focusChangeListener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                );
                Log.i(TAG, "Audio focus requested (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, Legacy): result=" + res);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to request audio focus: " + t.getMessage());
        }
    }

    private synchronized void abandonMediaAudioFocus() {
        if (audioManager == null) {
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (audioFocusRequest != null) {
                    int res = audioManager.abandonAudioFocusRequest(audioFocusRequest);
                    audioFocusRequest = null;
                    Log.i(TAG, "Audio focus abandoned (API 26+): result=" + res);
                }
            } else {
                int res = audioManager.abandonAudioFocus(focusChangeListener);
                Log.i(TAG, "Audio focus abandoned (Legacy): result=" + res);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to abandon audio focus: " + t.getMessage());
        }
    }

    public static synchronized AudioRecorderManager getInstance() {
        if (instance == null) {
            instance = new AudioRecorderManager();
        }
        return instance;
    }

    public boolean isRecording() {
        return isRecording;
    }

    public boolean isRecordingActive() {
        return isRecording;
    }

    public boolean isSpeaking() {
        return isSpeechActive.get();
    }

    public boolean hasPendingUtterance() {
        if (isSpeechActive.get()) return true;
        synchronized (pcmLock) {
            return currentSentencePcm != null && currentSentencePcm.size() > 0;
        }
    }

    int getInFlightSegmentsCount() {
        return inFlightSegments.get();
    }

    boolean isAwaitingDrain() {
        return isAwaitingDrain;
    }

    void setAwaitingDrain(boolean awaiting) {
        this.isAwaitingDrain = awaiting;
    }

    int incrementInFlightSegments() {
        return inFlightSegments.incrementAndGet();
    }

    int getSessionId() {
        return sessionEpoch.get();
    }

    boolean hasPendingSpeechOnset() {
        return hasPendingSpeechOnset.get();
    }

    boolean isSwiftKeySpeaking() {
        return isSwiftKeySpeaking.get();
    }

    void handleSpeechOnsetForTest(int sessionId) {
        handleSpeechOnset(sessionId);
    }

    void handleSpeechOffsetForTest(int sessionId) {
        handleSpeechOffset(sessionId);
    }

    void setRecordingForTest(boolean recording) {
        this.isRecording = recording;
    }

    /** Current editor is a password/incognito field: its dictation is never copied to the clipboard. */
    public static void setInputFieldSensitive(boolean sensitive) {
        inputFieldSensitive = sensitive;
    }

    /**
     * The user tapped the mic while we record. Finish exactly like the silence auto-stop (pending
     * speech is still transcribed and written) and consume the tap; SwiftKey would turn it into
     * Over(BUTTON) -> destroy() -> cancel(), dropping the tail. Not recording: SwiftKey handles it.
     */
    public synchronized boolean finishOnUserTap() {
        if (!isRecording) {
            return false;
        }
        Log.i(TAG, "Mic tapped while recording: finishing session " + sessionEpoch.get() + " like auto-stop");
        stopListening();
        return true;
    }

    private void copyToSystemClipboard(String text) {
        Context ctx = appContext;
        if (ctx == null) {
            return;
        }
        android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("SwiftKey Whisper", text));
            Log.i(TAG, "Session text copied to clipboard (" + text.length() + " chars)");
        }
    }

    /** Main thread: show the native words of the current utterance as SwiftKey's live partial. */
    private void onPreviewChanged(int sessionId) {
        NativePreviewEngine p = preview;
        if (p == null || sessionId != sessionEpoch.get() || !isRecording || !isSwiftKeySpeaking.get()) {
            return;
        }
        String text = p.aligner.previewText();
        if (text.isEmpty() || text.equals(lastShownPreview)) {
            return;
        }
        lastShownPreview = text;
        Log.d(TAG, "Native preview partial shown (" + text.length() + " chars) [session " + sessionId + "]");
        RecognitionListener listener = currentListener;
        if (listener != null) {
            listener.onPartialResults(createResultsBundle(text, false));
        }
    }

    /** Our VAD closed a segment: its native words become the fallback if Whisper returns nothing. */
    private String takeNativeSegment() {
        NativePreviewEngine p = preview;
        lastShownPreview = null;
        return p != null ? p.aligner.markBoundary() : null;
    }

    private void rememberFallback(int seq, String nativeText) {
        if (nativeText != null && !nativeText.trim().isEmpty()) {
            nativeFallbacks.put(seq, nativeText);
        }
    }

    /** Whisper text, or the native text of the same segment when Whisper produced nothing. */
    private String finalTextFor(int seq, String whisperText) {
        String nativeText = nativeFallbacks.remove(seq);
        String chosen = PreviewAligner.pickFinal(whisperText, nativeText);
        if (chosen != null && chosen != whisperText) {
            Log.i(TAG, "Whisper gave no text for seq " + seq + ", using native preview text");
        }
        return chosen;
    }

    private void stopPreview(boolean cancelNow) {
        NativePreviewEngine p = preview;
        preview = null;
        lastShownPreview = null;
        if (p != null) {
            if (cancelNow) {
                p.cancel();
            } else {
                p.finish();
            }
        }
    }

    public synchronized void startRecording(RecognitionListener listener, ConfigManager config, String dynamicLang) {
        startRecording(this.appContext, listener, config, dynamicLang);
    }

    public synchronized void startRecording(Context context, RecognitionListener listener, ConfigManager config, String dynamicLang) {
        if (isRecording) {
            cancel();
        }

        this.appContext = context;
        if (context != null) {
            EarconPlayer.getInstance(context);
            if (diagStore == null && context.getCacheDir() != null) {
                // Last 5 WAVs sent to Whisper, for truncation/duplication forensics (see skill: log forensics).
                diagStore = new DiagnosticWavStore(new File(context.getCacheDir(), "swiftkey_whisper_diag"), DIAG_WAV_KEEP);
            }
        }

        final int sessionId = sessionEpoch.incrementAndGet();
        utteranceEpoch.incrementAndGet();
        inFlightSegments.set(0);
        isSpeechActive.set(false);
        isSwiftKeySpeaking.set(false);
        hasPendingSpeechOnset.set(false);
        sequencer.reset();
        isAwaitingDrain = false;
        this.currentListener = listener;
        this.currentConfig = config;
        this.currentLanguage = dynamicLang;
        this.currentConfig.clearContext(); // Reset session context
        clipboard.begin(config.isCopyToClipboard(), inputFieldSensitive);
        stopPreview(true);
        nativeFallbacks.clear();

        int minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT);
        int bufferSize = Math.max(minBufferSize, 4096);

        try {
            audioRecord = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
            );

            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord initialization failed");
                if (listener != null) {
                    mainHandler.post(() -> listener.onError(SpeechRecognizer.ERROR_AUDIO));
                }
                return;
            }

            effectsHelper.attach(audioRecord.getAudioSessionId());

            synchronized (pcmLock) {
                currentSentencePcm = new ByteArrayOutputStream();
            }

            // Initialize VAD with configured silence threshold (e.g. 750ms)
            int silenceTimeout = config != null ? config.getSilenceTimeoutMs() : ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS;
            vad = new VoiceActivityDetector(appContext, silenceTimeout, new VoiceActivityDetector.VadListener() {
                @Override
                public void onSpeechStart() {
                    handleSpeechOnset(sessionId);
                }

                @Override
                public void onSpeechEnd() {
                    handleSpeechOffset(sessionId);
                }

                @Override
                public void onAcousticBoundary() {
                    handleAcousticBoundary(sessionId);
                }
            });

            audioRecord.startRecording();
            isRecording = true;
            isSpeechActive.set(false);

            if (config.isNativePreviewEnabled()) {
                String previewLang = dynamicLang != null && !dynamicLang.trim().isEmpty() ? dynamicLang : config.getLanguage();
                preview = NativePreviewEngine.start(appContext, previewLang, () -> onPreviewChanged(sessionId));
            }

            requestMediaAudioFocus();

            Log.i(TAG, "Audio recording pipeline started (VOICE_RECOGNITION, 16kHz Mono) [session " + sessionId + "]");

            // Arm 10-minute maximum session safety timeout matching SwiftKey native
            sessionTimeoutRunnable = () -> {
                Log.w(TAG, "Max session safety timeout reached (10 minutes) for session " + sessionId);
                stopListening();
            };
            mainHandler.postDelayed(sessionTimeoutRunnable, MAX_SESSION_TIMEOUT_MS);

            // Arm initial auto-stop timer (allowing generous time before first word)
            int autoStopMs = config != null ? config.getAutoStopTimeoutMs() : ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS;
            if (autoStopMs > 0) {
                scheduleAutoStop(sessionId, Math.max(4000L, autoStopMs * 2L));
            }

            // SwiftKey contract: signal readiness immediately (0ms delay, instant native response)
            if (listener != null) {
                final RecognitionListener targetListener = listener;
                mainHandler.post(() -> {
                    if (sessionId == sessionEpoch.get() && isRecording && targetListener == currentListener) {
                        targetListener.onReadyForSpeech(new Bundle());
                        if (appContext != null) {
                            EarconPlayer.getInstance(appContext).playOpen();
                        }
                    }
                });
            }

            recordingThread = new Thread(new RecordingRunnable(bufferSize, sessionId), "WhisperAudioCapture-" + sessionId);
            recordingThread.start();

        } catch (SecurityException se) {
            Log.e(TAG, "RECORD_AUDIO permission missing", se);
            if (listener != null) {
                mainHandler.post(() -> listener.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS));
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to start AudioRecord", t);
            if (listener != null) {
                mainHandler.post(() -> listener.onError(SpeechRecognizer.ERROR_AUDIO));
            }
        }
    }

    private void handleSpeechOnset(int sessionId) {
        if (sessionId != sessionEpoch.get() || !isRecording) {
            return;
        }
        cancelAutoStop();
        final int utteranceId = utteranceEpoch.incrementAndGet();
        isSpeechActive.set(true);

        if (inFlightSegments.get() > 0) {
            hasPendingSpeechOnset.set(true);
            Log.i(TAG, "Speech onset queued: waiting for in-flight segments (" + inFlightSegments.get() + ") to drain before notifying SwiftKey [session " + sessionId + ", utterance " + utteranceId + "]");
        } else {
            hasPendingSpeechOnset.set(false);
            dispatchBeginningOfSpeech(sessionId, utteranceId);
        }

        synchronized (pcmLock) {
            if (currentSentencePcm != null) {
                currentSentencePcm.reset();
                byte[] preRoll = vad.getPreRollBytes();
                if (preRoll != null && preRoll.length > 0) {
                    currentSentencePcm.write(preRoll, 0, preRoll.length);
                }
            }
        }

        partialSequenceGenerator.set(0);
        lastDeliveredSequenceId = 0;
        lastPartialAudioBytes = 0;
        isPartialInFlight.set(false);
        hasPendingBoundary.set(false);

        if (vad != null) {
            vad.notifyPartialDispatched();
        }
    }

    private void dispatchBeginningOfSpeech(int sessionId, int utteranceId) {
        isSwiftKeySpeaking.set(true);
        Log.i(TAG, "Speech onset: activating SwiftKey speaking state & Lottie animation [session " + sessionId + ", utterance " + utteranceId + "]");

        final RecognitionListener listener = currentListener;
        if (listener != null) {
            mainHandler.post(() -> {
                if (sessionId == sessionEpoch.get() && utteranceId == utteranceEpoch.get() && isRecording && currentListener == listener) {
                    listener.onBeginningOfSpeech();
                }
            });
        }
    }

    private void handleSpeechOffset(int sessionId) {
        if (sessionId != sessionEpoch.get() || !isRecording) {
            return;
        }
        if (!isSpeechActive.compareAndSet(true, false)) {
            return;
        }
        final int utteranceId = utteranceEpoch.get();
        Log.i(TAG, "Speech offset: pausing speaking state & finalizing sentence segment [session " + sessionId + ", utterance " + utteranceId + "]");

        hasPendingSpeechOnset.set(false);

        if (isSwiftKeySpeaking.compareAndSet(true, false)) {
            final RecognitionListener listener = currentListener;
            if (listener != null) {
                mainHandler.post(() -> {
                    if (sessionId == sessionEpoch.get() && utteranceId == utteranceEpoch.get() && isRecording && currentListener == listener) {
                        listener.onEndOfSpeech();
                    }
                });
            }
        }

        stopPartialScheduler();
        WhisperClient.cancelPartialRequests();
        isPartialInFlight.set(false);
        hasPendingBoundary.set(false);

        // Arm auto-stop timer after sentence ends
        int autoStopMs = currentConfig != null ? currentConfig.getAutoStopTimeoutMs() : ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS;
        if (autoStopMs > 0) {
            scheduleAutoStop(sessionId, autoStopMs);
        }

        byte[] pcmData;
        synchronized (pcmLock) {
            pcmData = currentSentencePcm != null ? currentSentencePcm.toByteArray() : new byte[0];
            if (currentSentencePcm != null) {
                currentSentencePcm.reset();
            }
        }
        String nativeText = takeNativeSegment();

        if (pcmData.length < 9600) {
            Log.d(TAG, "Sentence audio too short (" + pcmData.length + " bytes), ignoring.");
            return;
        }

        inFlightSegments.incrementAndGet();
        final int seq = sequencer.reserve();
        rememberFallback(seq, nativeText);
        segmentExecutor.execute(() -> processSentenceSegment(sessionId, seq, pcmData));
    }

    /** Called by the sequencer, in spoken order, with the text of one finished segment. */
    private void emitSegmentText(String text) {
        final int sessionId = sessionEpoch.get();
        Log.i(TAG, "Segment transcription committed: " + text);
        if (currentConfig != null) {
            currentConfig.appendContextText(text);
        }
        clipboard.append(text);
        final RecognitionListener listener = currentListener;
        if (listener != null) {
            mainHandler.post(() -> {
                if (sessionId == sessionEpoch.get() && currentListener == listener) {
                    listener.onPartialResults(createResultsBundle(text, true));
                }
            });
        }
    }

    private void processSentenceSegment(int sessionId, int seq, byte[] pcmData) {
        if (sessionId != sessionEpoch.get()) {
            onSegmentFinished(sessionId);
            return;
        }

        byte[] cleanPcm = prepareSegmentPcm(pcmData);

        byte[] wavBytes = WavWriter.pcmToWav(cleanPcm, SAMPLE_RATE, 1, 16);
        Log.i(TAG, "Submitting sentence segment to Whisper (" + wavBytes.length + " bytes WAV, " + (wavBytes.length - 44) / 32 + " ms audio, silence trimmed " + (pcmData.length - cleanPcm.length) / 32 + " ms) [session " + sessionId + ", seq " + seq + "]");

        final int[] retryAttempts = new int[]{0};
        final int MAX_SEGMENT_RETRIES = 3;

        WhisperClient.transcribeSegment(wavBytes, currentConfig, currentLanguage, new WhisperClient.TranscriptionCallback() {
            @Override
            public void onSuccess(String text) {
                try {
                    if (sessionId != sessionEpoch.get()) {
                        Log.d(TAG, "Segment transcription dropped because session changed [session " + sessionId + "]");
                        return;
                    }
                    if (text == null || text.trim().isEmpty()) {
                        Log.d(TAG, "Whisper returned empty segment text [seq " + seq + "]");
                    }
                    // Blank text still releases its slot so later segments are never held back.
                    sequencer.complete(seq, finalTextFor(seq, text));
                } finally {
                    onSegmentFinished(sessionId);
                }
            }

            @Override
            public void onError(String errorMessage) {
                Log.e(TAG, "Segment transcription error: " + errorMessage);
                if (isRetryableError(errorMessage) && retryAttempts[0] < MAX_SEGMENT_RETRIES) {
                    retryAttempts[0]++;
                    int delayMs = getRetryDelayMs(retryAttempts[0]);
                    Log.w(TAG, "Segment transcription hit transient error (" + errorMessage + "), retry attempt " + retryAttempts[0] + "/" + MAX_SEGMENT_RETRIES + " in " + delayMs + "ms [session " + sessionId + "]");
                    mainHandler.postDelayed(() -> {
                        if (sessionId == sessionEpoch.get()) {
                            WhisperClient.transcribeSegment(wavBytes, currentConfig, currentLanguage, this);
                        } else {
                            onSegmentFinished(sessionId);
                        }
                    }, delayMs);
                } else {
                    String fallback = finalTextFor(seq, null);
                    if (fallback != null) {
                        sequencer.complete(seq, fallback);
                    } else {
                        sequencer.fail(seq);
                    }
                    onSegmentFinished(sessionId);
                }
            }
        });
        // After the request is on the wire so it never delays transcription.
        saveDiagnosticWav(sessionId, seq, wavBytes);
    }

    /**
     * Tightens a segment by measured energy: ~100 ms lead, ~500 ms tail around the voiced audio.
     * Not a fixed-length cut: soft last words (which the VAD may class as silence) stay, while the
     * long silent tail that makes Whisper invent a leading filler word ("bu") is removed.
     */
    static byte[] prepareSegmentPcm(byte[] pcm) {
        return SegmentTrimmer.trim(pcm, SAMPLE_RATE);
    }

    private void saveDiagnosticWav(int sessionId, int seq, byte[] wavBytes) {
        final DiagnosticWavStore store = diagStore;
        if (store == null) {
            return;
        }
        File f = store.save(String.format(Locale.ROOT, "seg_%013d_s%d_q%d.wav", System.currentTimeMillis(), sessionId, seq), wavBytes);
        if (f != null) {
            Log.d(TAG, "Diagnostic WAV saved: " + f.getName());
        }
    }

    static boolean isFatalReadResult(int read) {
        return read < 0;
    }

    static boolean isRetryableError(String error) {
        if (error == null || error.trim().isEmpty()) {
            return false;
        }
        String lower = error.toLowerCase(Locale.ROOT);
        return lower.contains("rate limit")
                || lower.contains("timeout")
                || lower.contains("timed out")
                || lower.contains("failed to connect")
                || lower.contains("network error")
                || lower.contains("connection reset")
                || lower.contains("unexpected end of stream")
                || lower.contains("unknownhostexception")
                || lower.contains("unknown host")
                || lower.contains("500")
                || lower.contains("502")
                || lower.contains("503")
                || lower.contains("504");
    }

    static int getRetryDelayMs(int attempt) {
        return Math.min(attempt * 400, 1200);
    }

    void onSegmentFinished(int sessionId) {
        if (sessionId != sessionEpoch.get()) {
            return;
        }
        int remaining = inFlightSegments.decrementAndGet();
        if (remaining < 0) {
            inFlightSegments.set(0);
            remaining = 0;
        }
        Log.d(TAG, "Segment finished. Remaining in-flight: " + remaining + " [session " + sessionId + ", awaitingDrain=" + isAwaitingDrain + "]");
        if (remaining == 0) {
            if (isAwaitingDrain) {
                isAwaitingDrain = false;
                Log.i(TAG, "All in-flight segments drained, delivering final empty results to close session " + sessionId);
                deliverFinalResults(sessionId, "");
            } else if (isSpeechActive.get() && hasPendingSpeechOnset.compareAndSet(true, false)) {
                Log.i(TAG, "In-flight segments drained and speech currently active: dispatching queued speech onset [session " + sessionId + "]");
                dispatchBeginningOfSpeech(sessionId, utteranceEpoch.get());
            }
        }
    }

    public void handleAcousticBoundary(int sessionId) {
        final int utteranceId = utteranceEpoch.get();
        if (sessionId != sessionEpoch.get() || !isRecording || !isSpeechActive.get()) {
            return;
        }
        if (currentConfig == null || !currentConfig.isStreamingEnabled() || preview != null) {
            return; // native preview, when running, replaces Whisper streaming partials
        }

        byte[] snapshot;
        synchronized (pcmLock) {
            snapshot = currentSentencePcm != null ? currentSentencePcm.toByteArray() : null;
        }

        if (snapshot == null || snapshot.length < MIN_PARTIAL_AUDIO_BYTES) {
            return;
        }

        if ((snapshot.length - lastPartialAudioBytes) < MIN_SPEECH_DELTA_BYTES) {
            return;
        }

        // Concurrency gating: allow only 1 in-flight partial request
        if (isPartialInFlight.get()) {
            long inFlightDuration = System.currentTimeMillis() - lastPartialDispatchTimeMs;
            if (inFlightDuration > PARTIAL_IN_FLIGHT_TIMEOUT_MS) {
                Log.w(TAG, "In-flight partial timed out (" + inFlightDuration + "ms), cancelling and resetting gate");
                WhisperClient.cancelPartialRequests();
                isPartialInFlight.set(false);
            } else {
                // Coalesce: mark pending boundary while partial in-flight
                hasPendingBoundary.set(true);
                Log.d(TAG, "Coalescing acoustic boundary: marked pending while partial in-flight (" + inFlightDuration + "ms)");
                return;
            }
        }

        dispatchPartialSnapshot(sessionId, utteranceId, snapshot);
    }

    private void checkAndDispatchPending(int sessionId) {
        if (hasPendingBoundary.compareAndSet(true, false)) {
            if (sessionId == sessionEpoch.get() && isRecording && isSpeechActive.get()) {
                segmentExecutor.execute(() -> handleAcousticBoundary(sessionId));
            }
        }
    }

    private void dispatchPartialSnapshot(int sessionId, int utteranceId, byte[] snapshot) {
        if (!isPartialInFlight.compareAndSet(false, true)) {
            return;
        }

        lastPartialDispatchTimeMs = System.currentTimeMillis();
        lastPartialAudioBytes = snapshot.length;
        final int seqId = partialSequenceGenerator.incrementAndGet();

        // Reset dynamic acoustic boundary decay on VAD
        if (vad != null) {
            vad.notifyPartialDispatched();
        }

        byte[] wavBytes = WavWriter.pcmToWav(snapshot, SAMPLE_RATE, 1, 16);
        Log.d(TAG, "Dispatching VAD-guided partial [seq " + seqId + ", " + wavBytes.length + " bytes WAV, session " + sessionId + ", utterance " + utteranceId + "]");

        WhisperClient.transcribePartial(wavBytes, currentConfig, currentLanguage, new WhisperClient.TranscriptionCallback() {
            @Override
            public void onSuccess(String text) {
                isPartialInFlight.set(false);
                checkAndDispatchPending(sessionId);

                if (sessionId != sessionEpoch.get() || utteranceId != utteranceEpoch.get() || !isRecording || !isSpeechActive.get()) {
                    Log.d(TAG, "Partial dropped: session/utterance expired or speech inactive [seq " + seqId + "]");
                    return;
                }

                if (text == null || text.trim().isEmpty()) {
                    return;
                }

                synchronized (sequenceFenceLock) {
                    if (seqId <= lastDeliveredSequenceId) {
                        Log.d(TAG, "Dropping out-of-order partial: seq " + seqId + " <= lastDelivered " + lastDeliveredSequenceId);
                        return;
                    }
                    lastDeliveredSequenceId = seqId;
                }

                final RecognitionListener listener = currentListener;
                if (listener != null) {
                    mainHandler.post(() -> {
                        if (sessionId == sessionEpoch.get() && utteranceId == utteranceEpoch.get() && currentListener == listener && isRecording && isSpeechActive.get()) {
                            Bundle bundle = createResultsBundle(text, false);
                            listener.onPartialResults(bundle);
                        }
                    });
                }
            }

            @Override
            public void onError(String errorMessage) {
                isPartialInFlight.set(false);
                checkAndDispatchPending(sessionId);
                Log.d(TAG, "Partial error suppressed [seq " + seqId + "]: " + errorMessage);
            }
        });
    }

    private void startPartialScheduler(int sessionId) {
        if (vad != null) {
            vad.notifyPartialDispatched();
        }
    }

    private void stopPartialScheduler() {
        if (partialTaskFuture != null) {
            partialTaskFuture.cancel(false);
            partialTaskFuture = null;
        }
        isPartialInFlight.set(false);
        hasPendingBoundary.set(false);
    }

    private synchronized void scheduleAutoStop(int sessionId, long delayMs) {
        cancelAutoStop();
        if (currentConfig == null || delayMs <= 0) {
            return;
        }

        autoStopRunnable = () -> {
            if (sessionId == sessionEpoch.get() && isRecording && !isSpeechActive.get()) {
                Log.i(TAG, "Auto-stop threshold reached (" + delayMs + " ms silence). Stopping session " + sessionId);
                stopListening();
            }
        };
        mainHandler.postDelayed(autoStopRunnable, delayMs);
    }

    private synchronized void cancelAutoStop() {
        if (autoStopRunnable != null) {
            mainHandler.removeCallbacks(autoStopRunnable);
            autoStopRunnable = null;
        }
    }

    public synchronized void stopListening() {
        if (!isRecording) {
            return;
        }
        final int sessionId = sessionEpoch.get();
        final int utteranceId = utteranceEpoch.get();
        isRecording = false;
        isSpeechActive.set(false);
        hasPendingSpeechOnset.set(false);
        Log.i(TAG, "stopListening requested: finalizing session " + sessionId + ", utterance " + utteranceId);

        if (isSwiftKeySpeaking.compareAndSet(true, false)) {
            final RecognitionListener listener = currentListener;
            if (listener != null) {
                mainHandler.post(() -> {
                    if (sessionId == sessionEpoch.get() && currentListener == listener) {
                        listener.onEndOfSpeech();
                    }
                });
            }
        }

        if (appContext != null) {
            EarconPlayer.getInstance(appContext).playSuccess();
        }

        cancelAutoStop();

        if (sessionTimeoutRunnable != null) {
            mainHandler.removeCallbacks(sessionTimeoutRunnable);
            sessionTimeoutRunnable = null;
        }

        stopPartialScheduler();
        WhisperClient.cancelPartialRequests();

        try {
            effectsHelper.release();
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Error stopping AudioRecord: " + t.getMessage());
        }

        abandonMediaAudioFocus();

        if (vad != null) {
            vad.close();
            vad = null;
        }

        byte[] remainingPcm;
        synchronized (pcmLock) {
            remainingPcm = currentSentencePcm != null ? currentSentencePcm.toByteArray() : new byte[0];
            currentSentencePcm = null;
        }
        String nativeTail = takeNativeSegment();
        stopPreview(false);

        // Final closure: if audio was pending, transcribe it before closing
        if (remainingPcm.length > 9600) {
            inFlightSegments.incrementAndGet();
            final int tailSeq = sequencer.reserve();
            rememberFallback(tailSeq, nativeTail);
            byte[] wavBytes = WavWriter.pcmToWav(prepareSegmentPcm(remainingPcm), SAMPLE_RATE, 1, 16);
            final int[] retryAttempts = new int[]{0};
            final int MAX_TAIL_RETRIES = 3;
            WhisperClient.transcribeSegment(wavBytes, currentConfig, currentLanguage, new WhisperClient.TranscriptionCallback() {
                @Override
                public void onSuccess(String text) {
                    try {
                        if (sessionId == sessionEpoch.get()) {
                            sequencer.complete(tailSeq, finalTextFor(tailSeq, text));
                        }
                    } finally {
                        onSegmentFinished(sessionId);
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    Log.e(TAG, "Tail segment transcription error: " + errorMessage);
                    if (isRetryableError(errorMessage) && retryAttempts[0] < MAX_TAIL_RETRIES) {
                        retryAttempts[0]++;
                        int delayMs = getRetryDelayMs(retryAttempts[0]);
                        Log.w(TAG, "Tail segment transcription hit transient error (" + errorMessage + "), retry attempt " + retryAttempts[0] + "/" + MAX_TAIL_RETRIES + " in " + delayMs + "ms [session " + sessionId + "]");
                        mainHandler.postDelayed(() -> {
                            if (sessionId == sessionEpoch.get()) {
                                WhisperClient.transcribeSegment(wavBytes, currentConfig, currentLanguage, this);
                            } else {
                                onSegmentFinished(sessionId);
                            }
                        }, delayMs);
                    } else {
                        String fallback = finalTextFor(tailSeq, null);
                        if (fallback != null) {
                            sequencer.complete(tailSeq, fallback);
                        } else {
                            sequencer.fail(tailSeq);
                        }
                        onSegmentFinished(sessionId);
                    }
                }
            });
            segmentExecutor.execute(() -> saveDiagnosticWav(sessionId, tailSeq, wavBytes));
        }

        if (inFlightSegments.get() > 0) {
            isAwaitingDrain = true;
            Log.i(TAG, "stopListening: " + inFlightSegments.get() + " segment(s) in-flight, awaiting drain before delivering final results");
            mainHandler.postDelayed(() -> {
                if (sessionId == sessionEpoch.get() && isAwaitingDrain) {
                    Log.w(TAG, "Drain watchdog timeout reached (" + DRAIN_WATCHDOG_MS + "ms), flushing completed segments and forcing final closure [session " + sessionId + "]");
                    // Segments that already returned but are held behind a slower predecessor must not be lost.
                    sequencer.flushCompleted();
                    deliverFinalResults(sessionId, "");
                }
            }, DRAIN_WATCHDOG_MS);
        } else {
            deliverFinalResults(sessionId, "");
        }
    }

    void deliverFinalResults(int sessionId, String text) {
        if (sessionId != sessionEpoch.get()) {
            Log.d(TAG, "deliverFinalResults dropped for stale session " + sessionId);
            return;
        }
        isAwaitingDrain = false;
        clipboard.finish();
        final RecognitionListener listener = currentListener;
        if (listener != null) {
            mainHandler.post(() -> {
                if (sessionId == sessionEpoch.get() && currentListener == listener) {
                    Bundle finalBundle = createResultsBundle(text != null ? text : "", true);
                    // onResults unconditionally terminates SwiftKey session (o0)
                    listener.onResults(finalBundle);
                }
            });
        }
    }

    public synchronized void stopSessionOnEditorCleared() {
        if (!isRecording && !isAwaitingDrain) {
            return;
        }
        final int sessionId = sessionEpoch.get();
        final int utteranceId = utteranceEpoch.incrementAndGet();
        isRecording = false;
        isSpeechActive.set(false);
        isSwiftKeySpeaking.set(false);
        hasPendingSpeechOnset.set(false);
        isAwaitingDrain = false;
        inFlightSegments.set(0);
        sequencer.reset();
        stopPreview(true);
        nativeFallbacks.clear();
        Log.i(TAG, "stopSessionOnEditorCleared: host app sent message, stopping voice session [session " + sessionId + "]");

        if (appContext != null) {
            EarconPlayer.getInstance(appContext).playSuccess();
        }

        cancelAutoStop();
        stopPartialScheduler();
        WhisperClient.cancelAllRequests();

        try {
            effectsHelper.release();
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Throwable ignored) {}

        abandonMediaAudioFocus();

        synchronized (pcmLock) {
            currentSentencePcm = null;
        }

        if (vad != null) {
            vad.close();
            vad = null;
        }

        if (currentConfig != null) {
            currentConfig.clearContext();
        }

        deliverFinalResults(sessionId, "");
    }

    public synchronized void cancel() {
        boolean wasRecording = isRecording;
        sessionEpoch.incrementAndGet();
        utteranceEpoch.incrementAndGet();
        isRecording = false;
        isSpeechActive.set(false);
        isSwiftKeySpeaking.set(false);
        hasPendingSpeechOnset.set(false);
        isAwaitingDrain = false;
        inFlightSegments.set(0);
        sequencer.reset();
        clipboard.discard();
        stopPreview(true);
        nativeFallbacks.clear();

        if (wasRecording && appContext != null) {
            EarconPlayer.getInstance(appContext).playSuccess();
        }

        cancelAutoStop();

        if (sessionTimeoutRunnable != null) {
            mainHandler.removeCallbacks(sessionTimeoutRunnable);
            sessionTimeoutRunnable = null;
        }
        mainHandler.removeCallbacksAndMessages(null);

        stopPartialScheduler();
        WhisperClient.cancelAllRequests();

        try {
            effectsHelper.release();
            if (audioRecord != null) {
                audioRecord.stop();
                audioRecord.release();
                audioRecord = null;
            }
        } catch (Throwable ignored) {}

        abandonMediaAudioFocus();

        if (vad != null) {
            vad.close();
            vad = null;
        }

        synchronized (pcmLock) {
            currentSentencePcm = null;
        }

        currentListener = null;
        Log.i(TAG, "Audio recording cancelled and cleaned up");
    }

    private Bundle createResultsBundle(String text, boolean isFinal) {
        Bundle bundle = new Bundle();
        ArrayList<String> matches = new ArrayList<>(1);
        if (text != null && !text.trim().isEmpty()) {
            matches.add(text.trim());
        }
        bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, matches);
        bundle.putFloatArray("confidence_scores", new float[]{ 1.0f });
        bundle.putBoolean("final_result", isFinal);
        return bundle;
    }

    private class RecordingRunnable implements Runnable {
        private final int bufferSize;
        private final int sessionId;
        private volatile boolean bufferReceivedSent = false;

        RecordingRunnable(int bufferSize, int sessionId) {
            this.bufferSize = bufferSize;
            this.sessionId = sessionId;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[bufferSize];

            while (isRecording && sessionId == sessionEpoch.get()) {
                int read = audioRecord != null ? audioRecord.read(buffer, 0, buffer.length) : -1;
                if (isFatalReadResult(read)) {
                    // ERROR_DEAD_OBJECT / ERROR_INVALID_OPERATION etc.: the recorder will never deliver audio
                    // again. Without this the loop spins hot and the session hangs until the 10 min timeout.
                    if (isRecording && sessionId == sessionEpoch.get()) {
                        Log.e(TAG, "AudioRecord.read failed with code " + read + ", closing session " + sessionId + " (pending speech is still transcribed)");
                        mainHandler.post(() -> {
                            if (sessionId == sessionEpoch.get()) {
                                stopListening();
                            }
                        });
                    }
                    break;
                }
                if (read > 0) {
                    if (sessionId != sessionEpoch.get() || !isRecording) {
                        break;
                    }

                    boolean wasSpeaking = isSpeechActive.get();

                    // Continuous audio (silence included) for the native preview; never blocks.
                    NativePreviewEngine p = preview;
                    if (p != null) {
                        p.feed(buffer, read);
                    }

                    // Send to VAD engine
                    if (vad != null) {
                        vad.processBuffer(buffer, 0, read);
                    }

                    // If user is speaking and was already speaking before this buffer was processed,
                    // accumulate audio into current sentence. If speech onset just triggered during
                    // vad.processBuffer, handleSpeechOnset already seeded currentSentencePcm with
                    // this buffer via vad.getPreRollBytes(), avoiding duplicate audio/stuttering.
                    if (isSpeechActive.get() && wasSpeaking) {
                        synchronized (pcmLock) {
                            if (currentSentencePcm != null) {
                                currentSentencePcm.write(buffer, 0, read);
                            }
                        }
                    }

                    // Forward buffer event to SwiftKey ONCE to mark receivedAudioData = true
                    // SwiftKey only uses this to set f43337c = true for telemetry.
                    // Emitting on every read was flooding the main looper with 20 byte[] allocations/sec.
                    if (!bufferReceivedSent && currentListener != null) {
                        bufferReceivedSent = true;
                        final RecognitionListener listener = currentListener;
                        final byte[] copy = new byte[Math.min(read, 320)];
                        System.arraycopy(buffer, 0, copy, 0, copy.length);
                        mainHandler.post(() -> {
                            if (sessionId == sessionEpoch.get() && currentListener == listener) {
                                listener.onBufferReceived(copy);
                            }
                        });
                    }
                }
            }
        }
    }
}
