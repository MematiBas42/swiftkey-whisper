package com.nitro.swiftkeywhisper.network;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Removes text Whisper invents on silence/noise, per segment, without touching real speech.
 *
 * Field data (Groq whisper-large-v3, language=tr): pink noise -> "Altyazı M.K." with
 * no_speech_prob 0.17 / avg_logprob -0.07, so signals alone cannot catch it and the phrase list is
 * the primary guard. Real speech, including a spoken "Teşekkürler.", has no_speech_prob ~0.002.
 *
 * Rules, in order:
 *  1. Subtitle-credit family ("Altyazı M.K.", "Çeviri ve Altyazı M.K.") is cut out of any text.
 *  2. Whole segments equal to a video outro / credit line are dropped.
 *  3. Short phrases a user may really say ("Teşekkürler", "Thank you") are dropped only when the
 *     segment looks silent: no_speech_prob >= 0.1 or it ends past the clip; without metrics
 *     (plain json models) they are dropped as before.
 *  4. Whisper's own skip rule (no_speech_prob > 0.6 and avg_logprob < -1.0) and repetition loops
 *     (compression_ratio > 2.4).
 */
public final class HallucinationFilter {

    static final double SUSPICIOUS_NO_SPEECH_PROB = 0.1;
    static final double WHISPER_NO_SPEECH_THRESHOLD = 0.6;
    static final double WHISPER_LOGPROB_THRESHOLD = -1.0;
    static final double WHISPER_COMPRESSION_THRESHOLD = 2.4;
    static final double CLIP_END_TOLERANCE_SEC = 1.0;

    // "Altyazı M.K." family, optionally with "Çeviri (ve)" before or "ve Çeviri"/"Çeviri" around it.
    private static final Pattern SUBTITLE_CREDIT = Pattern.compile(
            "(?:[çc]eviri\\s+(?:ve\\s+)?)?altyaz[ıiİI]\\s+(?:ve\\s+[çc]eviri\\s+)?m\\s*\\.?\\s*k\\b\\.?(?:\\s+[çc]eviri\\b\\.?)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Normalized whole-segment matches that are never dictated. */
    private static final Set<String> ALWAYS_DROP = new HashSet<>(Arrays.asList(
            "altyazi",
            "izlediginiz icin tesekkurler",
            "izlediginiz icin tesekkur ederim",
            "izlediginiz icin tesekkur ederiz",
            "abone olmayi unutmayin",
            "begenmeyi ve abone olmayi unutmayin",
            "thank you for watching",
            "thanks for watching",
            "subtitles by",
            "subtitles by the amara org community",
            "please subscribe"
    ));

    /** Normalized substrings that mark a whole segment as a credit line. */
    private static final String[] ALWAYS_DROP_CONTAINS = {
            "amara org",
            "sesli betimleme dernegi"
    };

    /** Real dictation is possible: drop only on a silence signal (or without metrics, legacy). */
    private static final Set<String> AMBIGUOUS = new HashSet<>(Arrays.asList(
            "tesekkurler",
            "tesekkur ederim",
            "tesekkur ederiz",
            "thank you",
            "thanks"
    ));

    private static final Pattern PUNCTUATION_ONLY = Pattern.compile("^[\\p{P}\\s]*$");

    private HallucinationFilter() {}

    /** verbose_json carries per-segment metrics; gpt-4o-*-transcribe rejects it. */
    public static boolean supportsVerboseJson(String model) {
        return model != null && model.trim().toLowerCase(Locale.ROOT).startsWith("whisper");
    }

    /** Text of a transcription response (verbose_json or json) with hallucinations removed. */
    public static String fromResponse(JSONObject json) {
        if (json == null) {
            return "";
        }
        JSONArray segments = json.optJSONArray("segments");
        if (segments == null || segments.length() == 0) {
            return cleanText(json.optString("text", ""));
        }
        double duration = json.optDouble("duration", Double.NaN);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segments.length(); i++) {
            JSONObject seg = segments.optJSONObject(i);
            if (seg == null) {
                continue;
            }
            String kept = cleanSegment(seg, duration);
            if (!kept.isEmpty()) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(kept);
            }
        }
        return out.toString();
    }

    /** Text-only rules, for responses without segment metrics. */
    public static String cleanText(String text) {
        return clean(text, true);
    }

    private static String cleanSegment(JSONObject seg, double duration) {
        double noSpeech = seg.optDouble("no_speech_prob", Double.NaN);
        double logprob = seg.optDouble("avg_logprob", Double.NaN);
        double compression = seg.optDouble("compression_ratio", Double.NaN);
        double end = seg.optDouble("end", Double.NaN);

        if (noSpeech > WHISPER_NO_SPEECH_THRESHOLD && logprob < WHISPER_LOGPROB_THRESHOLD) {
            return "";
        }
        if (compression > WHISPER_COMPRESSION_THRESHOLD) {
            return "";
        }
        boolean hasMetrics = !Double.isNaN(noSpeech);
        boolean suspicious = (hasMetrics && noSpeech >= SUSPICIOUS_NO_SPEECH_PROB)
                || (!Double.isNaN(duration) && !Double.isNaN(end) && end > duration + CLIP_END_TOLERANCE_SEC);
        return clean(seg.optString("text", ""), !hasMetrics || suspicious);
    }

    private static String clean(String text, boolean dropAmbiguous) {
        if (text == null) {
            return "";
        }
        String cleaned = SUBTITLE_CREDIT.matcher(text).replaceAll(" ");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        if (PUNCTUATION_ONLY.matcher(cleaned).matches()) {
            return "";
        }
        String norm = normalize(cleaned);
        if (ALWAYS_DROP.contains(norm)) {
            return "";
        }
        for (String needle : ALWAYS_DROP_CONTAINS) {
            if (norm.contains(needle)) {
                return "";
            }
        }
        if (dropAmbiguous && AMBIGUOUS.contains(norm)) {
            return "";
        }
        return cleaned;
    }

    /** Lower case, Turkish dotless i folded, diacritics and punctuation removed, spaces collapsed. */
    static String normalize(String s) {
        String lower = s.toLowerCase(new Locale("tr", "TR")).replace('ı', 'i');
        String noMarks = Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return noMarks.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }
}
