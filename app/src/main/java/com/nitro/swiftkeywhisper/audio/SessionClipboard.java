package com.nitro.swiftkeywhisper.audio;

import android.text.InputType;
import android.util.Log;
import android.view.inputmethod.EditorInfo;

/**
 * Collects the text committed in one dictation session and copies it as ONE clipboard entry when
 * the session finishes normally. SwiftKey listens to the primary clip, so the entry also appears
 * in its clipboard history. Cancelled sessions, blank text and secret fields are never copied.
 * Thread-safe; a failing sink never reaches the caller.
 */
public final class SessionClipboard {
    private static final String TAG = "SwiftKeyWhisperClip";

    public interface Sink {
        void copy(String text);
    }

    private final Sink sink;
    private final StringBuilder text = new StringBuilder();
    private boolean armed;

    public SessionClipboard(Sink sink) {
        this.sink = sink;
    }

    /** New session: forget previous text; copy at the end only if enabled and not a secret field. */
    public synchronized void begin(boolean enabled, boolean sensitiveField) {
        text.setLength(0);
        armed = enabled && !sensitiveField;
    }

    public synchronized void append(String segment) {
        if (!armed || segment == null || segment.trim().isEmpty()) {
            return;
        }
        if (text.length() > 0) {
            text.append(' ');
        }
        text.append(segment.trim());
    }

    /** Session finished normally: copy once. */
    public void finish() {
        String out;
        synchronized (this) {
            out = armed && text.length() > 0 ? text.toString() : null;
            armed = false;
            text.setLength(0);
        }
        if (out == null) {
            return;
        }
        try {
            sink.copy(out);
        } catch (Throwable t) {
            Log.w(TAG, "Clipboard copy failed: " + t.getMessage());
        }
    }

    /** Session cancelled: nothing is copied. */
    public synchronized void discard() {
        armed = false;
        text.setLength(0);
    }

    /** Password variations and incognito editors (no personalized learning) are never copied. */
    public static boolean isSensitiveField(int inputType, int imeOptions) {
        if ((imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) {
            return true;
        }
        int cls = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        return cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }
}
