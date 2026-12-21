package com.nitro.swiftkeywhisper.audio;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import com.nitro.swiftkeywhisper.util.ReflectionHelper;

import java.io.FileDescriptor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Live preview from the device's default recognizer, fed with OUR microphone audio.
 *
 * Only one capture may own the mic (AudioPolicyService silences the others), so the recognizer
 * never opens it: our PCM goes through a pipe ({@link RecognizerIntent#EXTRA_AUDIO_SOURCE},
 * API 33+) in a segmented session. Verified on-device with com.google.android.tts: tr-TR partials
 * ~0.4 s behind speech, our AudioRecord not silenced.
 *
 * Isolation rules: the Whisper path never waits on this class. The pipe is non-blocking and chunks
 * are <= PIPE_BUF, so a write is atomic or dropped (never a torn sample). Any failure only ends the
 * preview for the session. Must be started on the main thread (SpeechRecognizer contract).
 */
public final class NativePreviewEngine {
    private static final String TAG = "SwiftKeyWhisperPreview";
    private static final int PIPE_CHUNK = 4096; // Linux PIPE_BUF: writes up to this size are atomic
    private static final long FINISH_GRACE_MS = 3000L;

    interface Callback {
        /** Main thread: the native transcript changed. */
        void onPreviewChanged();
    }

    private static final Set<Object> OWN = Collections.newSetFromMap(new WeakHashMap<>());

    final PreviewAligner aligner = new PreviewAligner();
    private final Handler handler = new Handler(Looper.getMainLooper()); // own queue: not cleared by the manager
    private final Callback callback;
    private final Object writeLock = new Object();

    private SpeechRecognizer recognizer;
    private ParcelFileDescriptor readEnd;
    private ParcelFileDescriptor writeEnd; // guarded by writeLock
    private volatile boolean released;
    private int droppedChunks;
    private int partialCount;

    private NativePreviewEngine(Callback callback) {
        this.callback = callback;
    }

    /** Returns a running engine, or null when unsupported or the recognizer cannot start. */
    static NativePreviewEngine start(Context context, String languageTag, Callback callback) {
        if (context == null || Build.VERSION.SDK_INT < 33) {
            return null;
        }
        NativePreviewEngine engine = new NativePreviewEngine(callback);
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                Log.i(TAG, "No recognition service available, preview disabled");
                return null;
            }
            engine.open(context, languageTag);
            return engine;
        } catch (Throwable t) {
            Log.w(TAG, "Native preview failed to start: " + t);
            engine.cancel();
            return null;
        }
    }

    /** True for recognizers created here (or their delegate), which the hooks must let through. */
    public static boolean isOwnRecognizer(Object recognizer) {
        if (recognizer == null) {
            return false;
        }
        synchronized (OWN) {
            if (OWN.isEmpty()) {
                return false;
            }
            if (OWN.contains(recognizer)) {
                return true;
            }
            for (Object own : OWN) {
                if (ReflectionHelper.getObjectField(own, "mDelegate") == recognizer) {
                    return true;
                }
            }
        }
        Object delegate = ReflectionHelper.getObjectField(recognizer, "mDelegate");
        if (delegate == null) {
            return false;
        }
        synchronized (OWN) {
            return OWN.contains(delegate);
        }
    }

    private void open(Context context, String languageTag) throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        readEnd = pipe[0]; // stays open until release: the service receives it asynchronously
        FileDescriptor fd = pipe[1].getFileDescriptor();
        Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK);
        synchronized (writeLock) {
            writeEnd = pipe[1];
        }

        recognizer = SpeechRecognizer.createSpeechRecognizer(context);
        synchronized (OWN) {
            OWN.add(recognizer);
            Object delegate = ReflectionHelper.getObjectField(recognizer, "mDelegate");
            if (delegate != null) {
                OWN.add(delegate);
            }
        }
        recognizer.setRecognitionListener(listener);

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        if (languageTag != null && !languageTag.trim().isEmpty()) {
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag.trim().replace('_', '-'));
        }
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
        intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
        recognizer.startListening(intent);
        Log.i(TAG, "Native preview started (lang=" + languageTag + ")");
    }

    /** Recording thread: forward 16 kHz mono PCM16. Never blocks; drops audio if the pipe is full. */
    void feed(byte[] pcm, int length) {
        if (released) {
            return;
        }
        synchronized (writeLock) {
            if (writeEnd == null) {
                return;
            }
            FileDescriptor fd = writeEnd.getFileDescriptor();
            for (int off = 0; off < length; off += PIPE_CHUNK) {
                int n = Math.min(PIPE_CHUNK, length - off) & ~1; // whole samples only
                if (n <= 0) {
                    break;
                }
                try {
                    Os.write(fd, pcm, off, n);
                } catch (ErrnoException e) {
                    if (e.errno == OsConstants.EAGAIN) {
                        if (droppedChunks++ % 50 == 0) {
                            Log.w(TAG, "Recognizer not reading, dropped " + droppedChunks + " chunk(s)");
                        }
                    } else {
                        Log.w(TAG, "Preview pipe closed (" + e.getMessage() + "), preview ends");
                        closeWriteEndLocked();
                        return;
                    }
                } catch (Throwable t) {
                    closeWriteEndLocked();
                    return;
                }
            }
        }
    }

    /** Recording stopped: end of audio lets the recognizer deliver its last words, then release. */
    void finish() {
        synchronized (writeLock) {
            closeWriteEndLocked();
        }
        handler.postDelayed(this::release, FINISH_GRACE_MS);
    }

    /** Session cancelled: stop at once. */
    void cancel() {
        synchronized (writeLock) {
            closeWriteEndLocked();
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            release();
        } else {
            handler.post(this::release);
        }
    }

    private void closeWriteEndLocked() {
        if (writeEnd != null) {
            try {
                writeEnd.close();
            } catch (Throwable ignored) {}
            writeEnd = null;
        }
    }

    private void release() {
        if (released) {
            return;
        }
        released = true;
        handler.removeCallbacksAndMessages(null);
        SpeechRecognizer r = recognizer;
        recognizer = null;
        if (r != null) {
            try {
                r.cancel();
                r.destroy();
            } catch (Throwable t) {
                Log.w(TAG, "Recognizer release failed: " + t.getMessage());
            }
            synchronized (OWN) {
                Object delegate = ReflectionHelper.getObjectField(r, "mDelegate");
                OWN.remove(r);
                if (delegate != null) {
                    OWN.remove(delegate);
                }
            }
        }
        if (readEnd != null) {
            try {
                readEnd.close();
            } catch (Throwable ignored) {}
            readEnd = null;
        }
        Log.i(TAG, "Native preview released");
    }

    private static String firstResult(Bundle results) {
        if (results == null) {
            return null;
        }
        ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private void notifyChanged() {
        if (released) {
            return;
        }
        try {
            callback.onPreviewChanged();
        } catch (Throwable t) {
            Log.w(TAG, "Preview callback failed: " + t.getMessage());
        }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle params) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rmsdB) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onEvent(int eventType, Bundle params) {}

        @Override
        public void onPartialResults(Bundle partialResults) {
            if (partialCount++ == 0) {
                Log.i(TAG, "First native partial received");
            }
            aligner.onNativePartial(firstResult(partialResults));
            notifyChanged();
        }

        @Override
        public void onSegmentResults(Bundle segmentResults) {
            aligner.onNativeSegment(firstResult(segmentResults));
            notifyChanged();
        }

        @Override
        public void onResults(Bundle results) {
            aligner.onNativeSegment(firstResult(results));
            notifyChanged();
            release();
        }

        @Override
        public void onEndOfSegmentedSession() {
            release();
        }

        @Override
        public void onError(int error) {
            // 7 (no match) at end of audio is normal; anything else just ends the preview.
            Log.i(TAG, "Native preview ended with recognizer error " + error);
            release();
        }
    };
}
