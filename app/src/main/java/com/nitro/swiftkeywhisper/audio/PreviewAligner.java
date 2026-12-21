package com.nitro.swiftkeywhisper.audio;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits the native recognizer's running transcript at Whisper segment boundaries.
 *
 * The native recognizer reports cumulative partials per native segment and a final text when its
 * own segment ends; its segments do not line up with ours. We keep the whole native transcript as
 * words and remember how many words existed when our VAD closed the last Whisper segment. The live
 * preview is everything after that mark; at the next boundary the same words become the fallback
 * text for that Whisper segment. Pure Java, thread-safe.
 */
final class PreviewAligner {
    private final List<String> committed = new ArrayList<>();
    private final List<String> partial = new ArrayList<>();
    private int mark = 0;

    synchronized void onNativePartial(String text) {
        partial.clear();
        addWords(partial, text);
    }

    synchronized void onNativeSegment(String text) {
        partial.clear();
        addWords(committed, text);
    }

    /** Words heard since the last boundary: what the user sees while speaking. */
    synchronized String previewText() {
        return join(all(), mark);
    }

    /** Our VAD closed a segment: returns its native text and starts a new preview. */
    synchronized String markBoundary() {
        List<String> words = all();
        String segment = join(words, mark);
        mark = words.size();
        return segment;
    }

    synchronized void reset() {
        committed.clear();
        partial.clear();
        mark = 0;
    }

    /** Whisper is the final text; the native text is used only when Whisper produced nothing. */
    static String pickFinal(String whisper, String nativeText) {
        if (whisper != null && !whisper.trim().isEmpty()) {
            return whisper;
        }
        if (nativeText != null && !nativeText.trim().isEmpty()) {
            return nativeText.trim();
        }
        return whisper;
    }

    private List<String> all() {
        List<String> words = new ArrayList<>(committed.size() + partial.size());
        words.addAll(committed);
        words.addAll(partial);
        return words;
    }

    private static void addWords(List<String> into, String text) {
        if (text == null) {
            return;
        }
        for (String w : text.trim().split("\\s+")) {
            if (!w.isEmpty()) {
                into.add(w);
            }
        }
    }

    private static String join(List<String> words, int from) {
        if (from >= words.size()) {
            return "";
        }
        return String.join(" ", words.subList(Math.max(0, from), words.size()));
    }
}
