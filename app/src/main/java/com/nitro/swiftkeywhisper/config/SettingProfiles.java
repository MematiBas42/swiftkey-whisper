package com.nitro.swiftkeywhisper.config;

/** Human-readable profile labels for the settings sliders. Pure Java (unit tested). */
public final class SettingProfiles {
    public static final String STREAMING_WARNING =
            "Warning: not efficient. Sends a request about every second while you speak and can hit API rate limits. Recommended: off.";

    public static final String PROMPT_WARNING =
            "Warning: leave this empty unless essential. When corrections or instructions are written here, the Whisper language model tends to repeat them and transcribe wrongly. Recommended: empty.";

    private SettingProfiles() {}

    public static String silenceProfile(int ms) {
        return ms <= 600 ? "(Ultra Fast)" : ms <= 1200 ? "(Balanced / Recommended)" : "(Long Sentence)";
    }

    public static String autoStopProfile(int ms) {
        return ms <= 1000 ? "(Ultra Fast)" : ms <= 3500 ? "(Recommended)" : "(Patient)";
    }
}
