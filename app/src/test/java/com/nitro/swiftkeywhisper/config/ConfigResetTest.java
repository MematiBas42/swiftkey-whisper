package com.nitro.swiftkeywhisper.config;

import com.nitro.swiftkeywhisper.audio.VadTuning;

import org.junit.Test;

import static org.junit.Assert.*;

public class ConfigResetTest {

    private static ConfigManager tweaked(String endpoint, String model) {
        ConfigManager c = new ConfigManager();
        c.setApiKey("gsk_testkey123");
        c.setEndpoint(endpoint);
        c.setModel(model);
        c.setLanguage("de");
        c.setPrompt("custom prompt");
        c.setSilenceTimeoutMs(2500);
        c.setAutoStopTimeoutMs(500);
        c.setAutoLanguage(false);
        c.setSoundEffectsEnabled(false);
        c.setEarconVolume(10);
        c.setCopyToClipboard(false);
        c.setNativePreviewEnabled(false);
        c.setVadOnsetThreshold(0.9f);
        c.setVadMinSpeechMs(320);
        c.setVadNoiseGateDbfs(-40);
        c.setDiagnosticRecording(true);
        return c;
    }

    @Test
    public void resetRestoresEveryDefaultButKeepsApiKey() {
        ConfigManager c = tweaked(ConfigManager.DEFAULT_ENDPOINT, "whisper-large-v3-turbo");
        c.resetToDefaults();
        assertEquals("gsk_testkey123", c.getApiKey());
        assertEquals(ConfigManager.DEFAULT_ENDPOINT, c.getEndpoint());
        assertEquals(ConfigManager.DEFAULT_MODEL, c.getModel());
        assertEquals(ConfigManager.getDefaultSystemLanguage(), c.getLanguage());
        assertEquals(ConfigManager.DEFAULT_PROMPT, c.getPrompt());
        assertEquals(ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS, c.getSilenceTimeoutMs());
        assertEquals(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS, c.getAutoStopTimeoutMs());
        assertEquals(ConfigManager.DEFAULT_AUTO_LANGUAGE, c.isAutoLanguage());
        assertEquals(ConfigManager.DEFAULT_SOUND_EFFECTS_ENABLED, c.isSoundEffectsEnabled());
        assertEquals(ConfigManager.DEFAULT_EARCON_VOLUME, c.getEarconVolume());
        assertEquals(ConfigManager.DEFAULT_COPY_TO_CLIPBOARD, c.isCopyToClipboard());
        assertEquals(ConfigManager.DEFAULT_NATIVE_PREVIEW, c.isNativePreviewEnabled());
        VadTuning d = VadTuning.defaults();
        assertEquals(d.onsetThreshold, c.getVadOnsetThreshold(), 1e-6);
        assertEquals(d.minSpeechMs, c.getVadMinSpeechMs());
        assertEquals(d.noiseGateDbfs, c.getVadNoiseGateDbfs());
        assertFalse(c.isDiagnosticRecording());
    }

    @Test
    public void resetKeepsCustomEndpointAndItsModel() {
        ConfigManager c = tweaked("https://my.route.example/v1/audio/transcriptions", "my-model");
        c.resetToDefaults();
        assertEquals("https://my.route.example/v1/audio/transcriptions", c.getEndpoint());
        assertEquals("a custom route's model name is part of the route", "my-model", c.getModel());
        assertEquals("gsk_testkey123", c.getApiKey());
        assertEquals(ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS, c.getSilenceTimeoutMs());
    }

    @Test
    public void blankEndpointCountsAsDefault() {
        ConfigManager c = tweaked("  ", "x");
        c.resetToDefaults();
        assertEquals(ConfigManager.DEFAULT_ENDPOINT, c.getEndpoint());
        assertEquals(ConfigManager.DEFAULT_MODEL, c.getModel());
    }

    @Test
    public void vadSettersClamp() {
        ConfigManager c = new ConfigManager();
        c.setVadOnsetThreshold(2f);
        assertEquals(VadTuning.MAX_ONSET, c.getVadOnsetThreshold(), 1e-6);
        c.setVadMinSpeechMs(1);
        assertEquals(VadTuning.MIN_SPEECH_MS_FLOOR, c.getVadMinSpeechMs());
        assertEquals(VadTuning.defaults().onsetThreshold, new ConfigManager().vadTuning().onsetThreshold, 1e-6);
    }
}
