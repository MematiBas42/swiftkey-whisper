package com.nitro.swiftkeywhisper.audio;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Eliminates prompt echo and n-gram repetitions across sentence segment boundaries.
 * Pure Java, thread-safe, zero Android dependencies.
 */
public final class OverlapDeduplicator {

    private static final Locale TR_LOCALE = Locale.forLanguageTag("tr");

    private OverlapDeduplicator() {
    }

    /**
     * Deduplicates any trailing suffix of {@code previousText} that is echoed as a
     * prefix of {@code currentText}.
     *
     * @param previousText Text of the immediately preceding segment (or null)
     * @param currentText  Text of the newly transcribed segment (or null)
     * @return Cleaned currentText with any duplicated prefix removed
     */
    public static String deduplicate(String previousText, String currentText) {
        if (previousText == null || previousText.trim().isEmpty() || currentText == null) {
            return currentText;
        }
        String trimmedCurr = currentText.trim();
        if (trimmedCurr.isEmpty()) {
            return currentText;
        }

        String[] prevWords = previousText.trim().split("\\s+");
        String[] currWords = trimmedCurr.split("\\s+");

        List<String> prevNorm = new ArrayList<>(prevWords.length);
        for (String w : prevWords) {
            String c = cleanToken(w);
            if (!c.isEmpty()) {
                prevNorm.add(c);
            }
        }

        List<String> currNorm = new ArrayList<>(currWords.length);
        for (String w : currWords) {
            String c = cleanToken(w);
            if (!c.isEmpty()) {
                currNorm.add(c);
            }
        }

        if (prevNorm.isEmpty() || currNorm.isEmpty()) {
            return currentText;
        }

        int maxK = Math.min(prevNorm.size(), currNorm.size());
        int bestK = 0;

        for (int k = maxK; k >= 1; k--) {
            boolean match = true;
            for (int i = 0; i < k; i++) {
                String p = prevNorm.get(prevNorm.size() - k + i);
                String c = currNorm.get(i);
                if (!p.equals(c)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                bestK = k;
                break;
            }
        }

        boolean shouldDeduplicate = (bestK >= 2) || (bestK == 1 && currNorm.size() == 1 && currNorm.get(0).length() >= 3);

        if (!shouldDeduplicate) {
            return currentText;
        }

        // Map bestK normalized tokens back to raw currWords
        // In most cases currWords.length corresponds to currNorm.length.
        int wordsToSkip = bestK;
        if (wordsToSkip >= currWords.length) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        for (int i = wordsToSkip; i < currWords.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(currWords[i]);
        }

        String result = sb.toString();
        if (!result.isEmpty() && Character.isUpperCase(trimmedCurr.charAt(0))) {
            result = Character.toUpperCase(result.charAt(0)) + result.substring(1);
        }
        return result;
    }

    private static String cleanToken(String token) {
        if (token == null) {
            return "";
        }
        // Strip leading and trailing non-alphanumeric punctuation
        int start = 0;
        int end = token.length();
        while (start < end && !Character.isLetterOrDigit(token.charAt(start))) {
            start++;
        }
        while (end > start && !Character.isLetterOrDigit(token.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return "";
        }
        return token.substring(start, end).toLowerCase(TR_LOCALE);
    }
}
