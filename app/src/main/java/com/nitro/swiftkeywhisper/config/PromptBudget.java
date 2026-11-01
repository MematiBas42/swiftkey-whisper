package com.nitro.swiftkeywhisper.config;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Fits the Whisper "prompt" (base prompt + recent dictated words) into Groq's hard limit.
 *
 * Groq rejects prompts above 896 characters/UTF-8 bytes with HTTP 400 (invalid_prompt); a long
 * dictation session grew the word-count-capped context to 993 chars and the segment was lost.
 * Turkish letters are 2 bytes in UTF-8, so the budget is measured in bytes with a safety margin.
 * Newest words win; the base prompt is kept first. Pure Java.
 */
public final class PromptBudget {
    /** Groq limit is 896; keep a margin for counting differences. */
    public static final int MAX_PROMPT_BYTES = 800;

    private PromptBudget() {}

    public static String fit(String base, List<String> recentWords, int maxBytes) {
        String b = base == null ? "" : base.trim();
        if (utf8Len(b) > maxBytes) {
            b = truncateOnWordBoundary(b, maxBytes);
        }
        int remaining = maxBytes - utf8Len(b) - (b.isEmpty() ? 0 : 1); // separating space after base
        StringBuilder tail = new StringBuilder();
        if (recentWords != null && remaining > 0) {
            int used = 0;
            int start = recentWords.size();
            for (int i = recentWords.size() - 1; i >= 0; i--) {
                String w = recentWords.get(i);
                if (w == null || w.isEmpty()) {
                    continue;
                }
                int add = utf8Len(w) + (used == 0 ? 0 : 1);
                if (used + add > remaining) {
                    break;
                }
                used += add;
                start = i;
            }
            for (int i = start; i < recentWords.size(); i++) {
                String w = recentWords.get(i);
                if (w == null || w.isEmpty()) {
                    continue;
                }
                if (tail.length() > 0) {
                    tail.append(' ');
                }
                tail.append(w);
            }
        }
        if (b.isEmpty()) {
            return tail.toString();
        }
        return tail.length() == 0 ? b : b + " " + tail;
    }

    private static String truncateOnWordBoundary(String s, int maxBytes) {
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (String w : s.split("\\s+")) {
            int add = utf8Len(w) + (out.length() == 0 ? 0 : 1);
            if (used + add > maxBytes) {
                break;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(w);
            used += add;
        }
        return out.toString();
    }

    private static int utf8Len(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }
}
