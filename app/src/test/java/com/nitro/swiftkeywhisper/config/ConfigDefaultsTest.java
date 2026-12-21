package com.nitro.swiftkeywhisper.config;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Locks the factory defaults to the settings proven stable in the field
 * (device: silence 1000, auto-stop 3000, earcon 50).
 */
public class ConfigDefaultsTest {
    @Test
    public void defaultsMatchFieldProvenStableSettings() {
        assertEquals(1000, ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS);
        assertEquals(3000, ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS);
        assertEquals(50, ConfigManager.DEFAULT_EARCON_VOLUME);
        assertTrue(ConfigManager.DEFAULT_AUTO_LANGUAGE);
        assertTrue(ConfigManager.DEFAULT_SOUND_EFFECTS_ENABLED);
        assertTrue(ConfigManager.DEFAULT_AUDIO_DUCKING_ENABLED);
        assertEquals("whisper-large-v3", ConfigManager.DEFAULT_MODEL);
        assertEquals("", ConfigManager.DEFAULT_PROMPT);
        assertTrue("dikte metni panoya da kopyalanir", ConfigManager.DEFAULT_COPY_TO_CLIPBOARD);
        assertTrue("konusurken native onizleme, finalde Whisper", ConfigManager.DEFAULT_NATIVE_PREVIEW);
    }

    @Test
    public void diagnosticRecordingIsOffByDefault() {
        assertFalse(ConfigManager.DEFAULT_DIAGNOSTIC_RECORDING);
        assertFalse(new ConfigManager().isDiagnosticRecording());
    }

    @Test
    public void whisperStreamingPartialsAreGone() {
        // Live text comes from the native preview; per-second Whisper partial requests were removed.
        for (String name : new String[]{"KEY_STREAMING_ENABLED", "KEY_PARTIAL_INTERVAL_MS",
                "DEFAULT_STREAMING_ENABLED", "DEFAULT_PARTIAL_INTERVAL_MS"}) {
            assertFalse(name, hasField(ConfigManager.class, name));
        }
        assertFalse(hasField(com.nitro.swiftkeywhisper.network.WhisperClient.class, "TAG_PARTIAL"));
        assertFalse(hasField(SettingProfiles.class, "STREAMING_WARNING"));
        for (java.lang.reflect.Method m : com.nitro.swiftkeywhisper.network.WhisperClient.class.getDeclaredMethods()) {
            assertFalse(m.getName(), m.getName().toLowerCase().contains("partial"));
        }
    }

    private static boolean hasField(Class<?> c, String name) {
        try {
            c.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    @Test
    public void defaultsFitSliderRangesAndSteps() {
        // activity_main.xml: silence 300..3000 step 50, auto-stop 0..5000 step 250, earcon 0..100 step 5
        assertTrue(ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS >= 300 && ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS <= 3000);
        assertEquals(0, (ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS - 300) % 50);
        assertTrue(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS <= 5000);
        assertEquals(0, ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS % 250);
        assertEquals(0, ConfigManager.DEFAULT_EARCON_VOLUME % 5);
    }

    @Test
    public void defaultProfilesAreLabelledRecommended() {
        assertTrue(SettingProfiles.silenceProfile(ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS).contains("Recommended"));
        assertTrue(SettingProfiles.autoStopProfile(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS).contains("Recommended"));
    }
}
