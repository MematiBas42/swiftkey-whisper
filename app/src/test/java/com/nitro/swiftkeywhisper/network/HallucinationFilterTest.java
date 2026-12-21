package com.nitro.swiftkeywhisper.network;

import org.json.JSONObject;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * Real Groq whisper-large-v3 verbose_json responses (test/resources/whisper) plus the Turkish
 * hallucination phrases documented in openai/whisper#2412, dikte#149, glossa#94.
 */
public class HallucinationFilterTest {

    private static JSONObject load(String name) throws Exception {
        try (InputStream in = HallucinationFilterTest.class.getResourceAsStream("/whisper/" + name)) {
            assertNotNull("missing resource " + name, in);
            return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static JSONObject oneSegment(String text, double noSpeech, double logprob, double compression,
                                         double end, double duration) throws Exception {
        JSONObject seg = new JSONObject()
                .put("start", 0).put("end", end).put("text", " " + text)
                .put("no_speech_prob", noSpeech).put("avg_logprob", logprob).put("compression_ratio", compression);
        return new JSONObject().put("text", " " + text).put("duration", duration)
                .put("segments", new org.json.JSONArray().put(seg));
    }

    // ---- real responses ----

    @Test
    public void realSpeechIsKeptIntact() throws Exception {
        assertEquals("Merhaba, bugün hava çok güzel. Yarın sabah toplantıya gideceğim ve raporu hazırlayacağım.",
                HallucinationFilter.fromResponse(load("groq_speech.json")));
    }

    @Test
    public void realNoiseHallucinationIsDropped() throws Exception {
        // pink noise: no_speech_prob 0.17, avg_logprob -0.07 -> signals alone would keep it
        assertEquals("", HallucinationFilter.fromResponse(load("groq_noise.json")));
    }

    @Test
    public void realSilenceHallucinationIsDropped() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(load("groq_silence.json")));
    }

    @Test
    public void realSpokenThanksIsKept() throws Exception {
        assertEquals("Teşekkürler.", HallucinationFilter.fromResponse(load("groq_tes.json")));
    }

    @Test
    public void speechFollowedByNoiseKeepsSpeech() throws Exception {
        assertEquals("Merhaba, bugün hava çok güzel. Yarın sabah toplantıya gideceğim ve raporu hazırlayacağım.",
                HallucinationFilter.fromResponse(load("groq_speech_noise.json")));
    }

    // ---- signal-gated ambiguous phrases ----

    @Test
    public void thanksWithSilenceSignalIsDropped() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(oneSegment("Teşekkürler.", 0.17, -0.1, 0.6, 1.0, 3.0)));
    }

    @Test
    public void thanksBeyondClipEndIsDropped() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(oneSegment("Teşekkür ederim.", 0.002, -0.1, 0.6, 29.98, 3.0)));
    }

    @Test
    public void thanksWithSpeechSignalIsKept() throws Exception {
        assertEquals("Thank you.", HallucinationFilter.fromResponse(oneSegment("Thank you.", 0.002, -0.2, 0.6, 0.9, 1.5)));
    }

    // ---- generic Whisper rules ----

    @Test
    public void whisperSilenceRuleDropsSegment() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(oneSegment("Bir şeyler oldu burada", 0.8, -1.4, 1.0, 2.0, 3.0)));
    }

    @Test
    public void repetitionLoopIsDropped() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(oneSegment("evet evet evet evet evet evet evet evet evet evet", 0.01, -0.3, 3.1, 4.0, 5.0)));
    }

    @Test
    public void onlyTheHallucinatedSegmentIsRemoved() throws Exception {
        JSONObject json = load("groq_speech.json");
        json.getJSONArray("segments").put(new JSONObject()
                .put("start", 7.0).put("end", 8.0).put("text", " Altyazı M.K.")
                .put("no_speech_prob", 0.0005).put("avg_logprob", -0.13).put("compression_ratio", 0.99));
        assertEquals("Merhaba, bugün hava çok güzel. Yarın sabah toplantıya gideceğim ve raporu hazırlayacağım.",
                HallucinationFilter.fromResponse(json));
    }

    @Test
    public void plainJsonResponseFallsBackToTextRules() throws Exception {
        assertEquals("", HallucinationFilter.fromResponse(new JSONObject().put("text", " Altyazı M.K.")));
        assertEquals("Yarın görüşürüz.", HallucinationFilter.fromResponse(new JSONObject().put("text", " Yarın görüşürüz.")));
    }

    // ---- text rules (json / gpt-4o models without metrics) ----

    @Test
    public void subtitleCreditFamilyIsAlwaysRemoved() {
        assertEquals("", HallucinationFilter.cleanText("Altyazı M.K."));
        assertEquals("", HallucinationFilter.cleanText("Altyazı MK"));
        assertEquals("", HallucinationFilter.cleanText("altyazı m.k"));
        assertEquals("", HallucinationFilter.cleanText("Çeviri ve Altyazı M.K."));
        assertEquals("", HallucinationFilter.cleanText("ALTYAZI M.K."));
        assertEquals("Çıkıyorum kardeş.", HallucinationFilter.cleanText("Çıkıyorum kardeş. Altyazı M.K."));
    }

    @Test
    public void videoOutroPhrasesAreRemoved() {
        assertEquals("", HallucinationFilter.cleanText("İzlediğiniz için teşekkürler."));
        assertEquals("", HallucinationFilter.cleanText("İzlediğiniz için teşekkür ederim."));
        assertEquals("", HallucinationFilter.cleanText("Abone olmayı unutmayın."));
        assertEquals("", HallucinationFilter.cleanText("Bu dizinin betimlemesi TRT tarafından Sesli Betimleme Derneği'ne yaptırılmıştır."));
        assertEquals("", HallucinationFilter.cleanText("Subtitles by the Amara.org community"));
        assertEquals("", HallucinationFilter.cleanText("Thanks for watching!"));
    }

    @Test
    public void legacyBehaviourWithoutMetricsIsPreserved() {
        assertEquals("", HallucinationFilter.cleanText("Thank you."));
        assertEquals("", HallucinationFilter.cleanText("Altyazı"));
        assertEquals("", HallucinationFilter.cleanText("..."));
    }

    @Test
    public void realSentencesContainingKeywordsAreKept() {
        assertEquals("Teşekkürler, şimdi bir kedi çiz.", HallucinationFilter.cleanText("Teşekkürler, şimdi bir kedi çiz."));
        assertEquals("Altyazı mkv dosyasına gömülü.", HallucinationFilter.cleanText("Altyazı mkv dosyasına gömülü."));
        assertEquals("Altyazıyı yarın eklerim.", HallucinationFilter.cleanText("Altyazıyı yarın eklerim."));
        assertEquals("Abone olmayı unutmayın dedi ama olmadım.", HallucinationFilter.cleanText("Abone olmayı unutmayın dedi ama olmadım."));
    }

    @Test
    public void nullAndBlankAreEmpty() {
        assertEquals("", HallucinationFilter.cleanText(null));
        assertEquals("", HallucinationFilter.cleanText("   "));
    }

    @Test
    public void verboseFormatOnlyForWhisperModels() {
        assertTrue(HallucinationFilter.supportsVerboseJson("whisper-large-v3"));
        assertTrue(HallucinationFilter.supportsVerboseJson("whisper-large-v3-turbo"));
        assertTrue(HallucinationFilter.supportsVerboseJson("whisper-1"));
        assertFalse(HallucinationFilter.supportsVerboseJson("gpt-4o-transcribe"));
        assertFalse(HallucinationFilter.supportsVerboseJson("gpt-4o-mini-transcribe"));
        assertFalse(HallucinationFilter.supportsVerboseJson(null));
    }
}
