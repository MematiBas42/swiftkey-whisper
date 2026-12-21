package com.nitro.swiftkeywhisper.config;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.util.LinkedList;
import java.util.Locale;

public class ConfigManager {
    private static final String TAG = "SwiftKeyWhisperConfig";
    public static final String PREFS_NAME = "swiftkey_whisper_prefs";

    public static final String KEY_API_KEY = "api_key";
    public static final String KEY_ENDPOINT = "endpoint";
    public static final String KEY_MODEL = "model";
    public static final String KEY_LANGUAGE = "language";
    public static final String KEY_PROMPT = "prompt";
    public static final String KEY_SILENCE_TIMEOUT_MS = "silence_timeout_ms";
    public static final String KEY_AUTO_LANGUAGE = "auto_language";
    public static final String KEY_SOUND_EFFECTS_ENABLED = "sound_effects_enabled";
    public static final String KEY_EARCON_VOLUME = "earcon_volume";
    public static final String KEY_AUTO_STOP_TIMEOUT_MS = "auto_stop_timeout_ms";
    public static final String KEY_AUDIO_DUCKING_ENABLED = "audio_ducking_enabled";
    public static final String KEY_COPY_TO_CLIPBOARD = "copy_to_clipboard";
    public static final String KEY_NATIVE_PREVIEW = "native_preview";
    public static final String KEY_DIAGNOSTIC_RECORDING = "diagnostic_recording";
    public static final String KEY_VAD_ONSET_THRESHOLD = "vad_onset_threshold";
    public static final String KEY_VAD_MIN_SPEECH_MS = "vad_min_speech_ms";
    public static final String KEY_VAD_NOISE_GATE_DBFS = "vad_noise_gate_dbfs";

    public static final String DEFAULT_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions";
    public static final String DEFAULT_MODEL = "whisper-large-v3";
    // Defaults = settings proven stable in the field.
    public static final int DEFAULT_SILENCE_TIMEOUT_MS = 1000; // 1s of silence closes a sentence segment
    public static final boolean DEFAULT_AUTO_LANGUAGE = true;
    public static final boolean DEFAULT_SOUND_EFFECTS_ENABLED = true;
    public static final int DEFAULT_EARCON_VOLUME = 50; // 0-100%
    public static final int DEFAULT_AUTO_STOP_TIMEOUT_MS = 3000; // 3s silence auto-terminates session to static mic
    public static final boolean DEFAULT_AUDIO_DUCKING_ENABLED = true;
    public static final boolean DEFAULT_COPY_TO_CLIPBOARD = true; // finished dictation also lands in clipboard history
    public static final boolean DEFAULT_DIAGNOSTIC_RECORDING = false; // privacy: no audio on disk unless asked
    public static final boolean DEFAULT_NATIVE_PREVIEW = true; // device recognizer shows live text, Whisper writes the final

    public static String getDefaultSystemLanguage() {
        try {
            String lang = Locale.getDefault().getLanguage();
            if (lang != null && !lang.trim().isEmpty()) {
                return lang.toLowerCase().trim();
            }
        } catch (Throwable ignored) {}
        return "en";
    }

    public static String getDefaultPromptForLanguage(String lang) {
        if (lang != null && lang.toLowerCase().startsWith("tr")) {
            return "Bu bir Türkçe ses kaydıdır. Cümle içinde deploy, commit, PR, pull request, merge, bug, build, pipeline, endpoint, refactor, backend, frontend gibi teknik İngilizce terimler geçebilir; Türkçe eklerle doğru ve hatasız yazılmalıdır.";
        } else if (lang != null && lang.toLowerCase().startsWith("de")) {
            return "Dies ist eine deutsche Sprachaufnahme. Bitte auf korrekte Zeichensetzung, Groß-/Kleinschreibung und technische Fachbegriffe achten.";
        } else {
            return "High accuracy speech transcription. Maintain proper capitalization, punctuation, and technical terminology.";
        }
    }

    public static final String DEFAULT_LANGUAGE = getDefaultSystemLanguage();
    public static final String DEFAULT_PROMPT = "";

    private String apiKey = "";
    private String endpoint = DEFAULT_ENDPOINT;
    private String model = DEFAULT_MODEL;
    private String language = getDefaultSystemLanguage();
    private String prompt = DEFAULT_PROMPT;
    private int silenceTimeoutMs = DEFAULT_SILENCE_TIMEOUT_MS;
    private boolean autoLanguage = DEFAULT_AUTO_LANGUAGE;
    private boolean soundEffectsEnabled = DEFAULT_SOUND_EFFECTS_ENABLED;
    private int earconVolume = DEFAULT_EARCON_VOLUME;
    private int autoStopTimeoutMs = DEFAULT_AUTO_STOP_TIMEOUT_MS;
    private boolean audioDuckingEnabled = DEFAULT_AUDIO_DUCKING_ENABLED;
    private boolean copyToClipboard = DEFAULT_COPY_TO_CLIPBOARD;
    private boolean nativePreview = DEFAULT_NATIVE_PREVIEW;
    private boolean diagnosticRecording = DEFAULT_DIAGNOSTIC_RECORDING;
    private float vadOnsetThreshold = com.nitro.swiftkeywhisper.audio.VadTuning.DEFAULT_ONSET;
    private int vadMinSpeechMs = com.nitro.swiftkeywhisper.audio.VadTuning.DEFAULT_MIN_SPEECH_MS;
    private int vadNoiseGateDbfs = com.nitro.swiftkeywhisper.audio.VadTuning.GATE_OFF_DBFS;

    // Rolling context history for Whisper prompt chaining (~150 words)
    private final LinkedList<String> recentWords = new LinkedList<>();
    private static final int MAX_CONTEXT_WORDS = 150;

    private static ConfigManager instance;

    public static synchronized ConfigManager getInstance(Context context) {
        if (instance == null) {
            instance = new ConfigManager();
            instance.load(context);
        }
        return instance;
    }

    /** Test hook: drop the cached singleton. */
    static synchronized void resetInstanceForTesting() {
        instance = null;
    }

    public static SharedPreferences getSharedPreferences(Context context) {
        if (context == null) {
            return null;
        }
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static String sanitizeApiKey(String key) {
        if (key == null) return "";
        String trimmed = key.replaceAll("[\\r\\n\\t ]+", "").trim();
        int gskIndex = trimmed.indexOf("gsk_");
        if (gskIndex != -1) {
            String sub = trimmed.substring(gskIndex);
            int end = 0;
            while (end < sub.length()) {
                char c = sub.charAt(end);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                    end++;
                } else {
                    break;
                }
            }
            return sub.substring(0, end);
        }
        return trimmed;
    }

    public synchronized void loadFromPreferences(SharedPreferences prefs) {
        if (prefs == null) return;
        try {
            this.apiKey = sanitizeApiKey(prefs.getString(KEY_API_KEY, this.apiKey != null ? this.apiKey : ""));
            this.endpoint = prefs.getString(KEY_ENDPOINT, DEFAULT_ENDPOINT);
            this.model = prefs.getString(KEY_MODEL, DEFAULT_MODEL);
            this.language = prefs.getString(KEY_LANGUAGE, DEFAULT_LANGUAGE);
            this.prompt = prefs.getString(KEY_PROMPT, DEFAULT_PROMPT);
            this.silenceTimeoutMs = prefs.getInt(KEY_SILENCE_TIMEOUT_MS, DEFAULT_SILENCE_TIMEOUT_MS);
            this.autoLanguage = prefs.getBoolean(KEY_AUTO_LANGUAGE, DEFAULT_AUTO_LANGUAGE);
            this.soundEffectsEnabled = prefs.getBoolean(KEY_SOUND_EFFECTS_ENABLED, DEFAULT_SOUND_EFFECTS_ENABLED);
            this.earconVolume = prefs.getInt(KEY_EARCON_VOLUME, DEFAULT_EARCON_VOLUME);
            this.autoStopTimeoutMs = prefs.getInt(KEY_AUTO_STOP_TIMEOUT_MS, DEFAULT_AUTO_STOP_TIMEOUT_MS);
            this.audioDuckingEnabled = prefs.getBoolean(KEY_AUDIO_DUCKING_ENABLED, DEFAULT_AUDIO_DUCKING_ENABLED);
            this.copyToClipboard = prefs.getBoolean(KEY_COPY_TO_CLIPBOARD, DEFAULT_COPY_TO_CLIPBOARD);
            this.nativePreview = prefs.getBoolean(KEY_NATIVE_PREVIEW, DEFAULT_NATIVE_PREVIEW);
            this.diagnosticRecording = prefs.getBoolean(KEY_DIAGNOSTIC_RECORDING, DEFAULT_DIAGNOSTIC_RECORDING);
            com.nitro.swiftkeywhisper.audio.VadTuning t = new com.nitro.swiftkeywhisper.audio.VadTuning(
                    prefs.getFloat(KEY_VAD_ONSET_THRESHOLD, com.nitro.swiftkeywhisper.audio.VadTuning.DEFAULT_ONSET),
                    prefs.getInt(KEY_VAD_MIN_SPEECH_MS, com.nitro.swiftkeywhisper.audio.VadTuning.DEFAULT_MIN_SPEECH_MS),
                    prefs.getInt(KEY_VAD_NOISE_GATE_DBFS, com.nitro.swiftkeywhisper.audio.VadTuning.GATE_OFF_DBFS));
            this.vadOnsetThreshold = t.onsetThreshold;
            this.vadMinSpeechMs = t.minSpeechMs;
            this.vadNoiseGateDbfs = t.noiseGateDbfs;
        } catch (Throwable t) {
            Log.w(TAG, "Failed reading preferences: " + t.getMessage());
        }
    }

    public synchronized void load(Context context) {
        if (context == null) {
            return;
        }
        try {
            SharedPreferences prefs = getSharedPreferences(context);
            if (prefs != null) {
                loadFromPreferences(prefs);
            }
        } catch (Throwable t) {
            // Direct Boot: credential-encrypted storage is unavailable until the user unlocks the
            // device (IllegalStateException). Keep current/default values; callers refresh later.
            Log.w(TAG, "Local preferences unavailable, keeping current values: " + t.getMessage());
        }
    }

    public synchronized void saveToSharedPreferences(SharedPreferences prefs) {
        if (prefs == null) return;
        prefs.edit()
                .putString(KEY_API_KEY, apiKey)
                .putString(KEY_ENDPOINT, endpoint)
                .putString(KEY_MODEL, model)
                .putString(KEY_LANGUAGE, language)
                .putString(KEY_PROMPT, prompt)
                .putInt(KEY_SILENCE_TIMEOUT_MS, silenceTimeoutMs)
                .putBoolean(KEY_AUTO_LANGUAGE, autoLanguage)
                .putBoolean(KEY_SOUND_EFFECTS_ENABLED, soundEffectsEnabled)
                .putInt(KEY_EARCON_VOLUME, earconVolume)
                .putInt(KEY_AUTO_STOP_TIMEOUT_MS, autoStopTimeoutMs)
                .putBoolean(KEY_AUDIO_DUCKING_ENABLED, audioDuckingEnabled)
                .putBoolean(KEY_COPY_TO_CLIPBOARD, copyToClipboard)
                .putBoolean(KEY_NATIVE_PREVIEW, nativePreview)
                .putBoolean(KEY_DIAGNOSTIC_RECORDING, diagnosticRecording)
                .putFloat(KEY_VAD_ONSET_THRESHOLD, vadOnsetThreshold)
                .putInt(KEY_VAD_MIN_SPEECH_MS, vadMinSpeechMs)
                .putInt(KEY_VAD_NOISE_GATE_DBFS, vadNoiseGateDbfs)
                .apply();
    }

    public synchronized void save(Context context) {
        if (context == null) return;
        try {
            SharedPreferences prefs = getSharedPreferences(context);
            if (prefs != null) {
                saveToSharedPreferences(prefs);
                Log.i(TAG, "Saved local private preferences to " + PREFS_NAME);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Error saving local SharedPreferences", t);
        }

        try {
            io.github.libxposed.service.XposedService svc = com.nitro.swiftkeywhisper.App.getService();
            if (svc != null) {
                SharedPreferences remotePrefs = svc.getRemotePreferences(PREFS_NAME);
                if (remotePrefs != null) {
                    saveToSharedPreferences(remotePrefs);
                    Log.i(TAG, "Saved remote preferences to LSPosed daemon: " + PREFS_NAME);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "RemotePreferences not available or not bound: " + t.getMessage());
        }
    }

    public synchronized void appendContextText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        String[] words = text.trim().split("\\s+");
        for (String w : words) {
            recentWords.add(w);
        }
        while (recentWords.size() > MAX_CONTEXT_WORDS) {
            recentWords.removeFirst();
        }
    }

    public synchronized String getChainedPrompt() {
        // Groq rejects prompts > 896 chars/bytes (HTTP 400): fit by UTF-8 bytes, newest words win.
        return PromptBudget.fit(prompt, recentWords, PromptBudget.MAX_PROMPT_BYTES);
    }

    public synchronized void clearContext() {
        recentWords.clear();
    }

    // Getters and Setters
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = sanitizeApiKey(apiKey); }

    public String getEndpoint() { return endpoint; }
    public void setEndpoint(String endpoint) { this.endpoint = endpoint; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }

    public int getSilenceTimeoutMs() { return silenceTimeoutMs; }
    public void setSilenceTimeoutMs(int silenceTimeoutMs) { this.silenceTimeoutMs = silenceTimeoutMs; }



    public boolean isAutoLanguage() { return autoLanguage; }
    public void setAutoLanguage(boolean autoLanguage) { this.autoLanguage = autoLanguage; }

    public boolean isSoundEffectsEnabled() { return soundEffectsEnabled; }
    public void setSoundEffectsEnabled(boolean soundEffectsEnabled) { this.soundEffectsEnabled = soundEffectsEnabled; }

    public int getEarconVolume() { return earconVolume; }
    public void setEarconVolume(int earconVolume) { this.earconVolume = Math.max(0, Math.min(100, earconVolume)); }

    public int getAutoStopTimeoutMs() { return autoStopTimeoutMs; }
    public void setAutoStopTimeoutMs(int autoStopTimeoutMs) { this.autoStopTimeoutMs = autoStopTimeoutMs; }

    public boolean isAudioDuckingEnabled() { return audioDuckingEnabled; }
    public void setAudioDuckingEnabled(boolean audioDuckingEnabled) { this.audioDuckingEnabled = audioDuckingEnabled; }

    public boolean isCopyToClipboard() { return copyToClipboard; }
    public void setCopyToClipboard(boolean copyToClipboard) { this.copyToClipboard = copyToClipboard; }

    public boolean isNativePreviewEnabled() { return nativePreview; }
    public void setNativePreviewEnabled(boolean nativePreview) { this.nativePreview = nativePreview; }

    public boolean isDiagnosticRecording() { return diagnosticRecording; }
    public void setDiagnosticRecording(boolean v) { this.diagnosticRecording = v; }

    public float getVadOnsetThreshold() { return vadOnsetThreshold; }
    public void setVadOnsetThreshold(float v) { this.vadOnsetThreshold = withVad(v, vadMinSpeechMs, vadNoiseGateDbfs).onsetThreshold; }

    public int getVadMinSpeechMs() { return vadMinSpeechMs; }
    public void setVadMinSpeechMs(int v) { this.vadMinSpeechMs = withVad(vadOnsetThreshold, v, vadNoiseGateDbfs).minSpeechMs; }

    public int getVadNoiseGateDbfs() { return vadNoiseGateDbfs; }
    public void setVadNoiseGateDbfs(int v) { this.vadNoiseGateDbfs = withVad(vadOnsetThreshold, vadMinSpeechMs, v).noiseGateDbfs; }

    public com.nitro.swiftkeywhisper.audio.VadTuning vadTuning() {
        return withVad(vadOnsetThreshold, vadMinSpeechMs, vadNoiseGateDbfs);
    }

    private static com.nitro.swiftkeywhisper.audio.VadTuning withVad(float onset, int minSpeech, int gate) {
        return new com.nitro.swiftkeywhisper.audio.VadTuning(onset, minSpeech, gate);
    }

    /** True when the endpoint is a user route rather than the built-in default. */
    public boolean hasCustomEndpoint() {
        return endpoint != null && !endpoint.trim().isEmpty() && !DEFAULT_ENDPOINT.equals(endpoint.trim());
    }

    /**
     * Restore every setting to its default. Kept: API key; a custom endpoint together with its model
     * (a route's model name belongs to that route, the default model may not exist there).
     */
    public synchronized void resetToDefaults() {
        boolean keepRoute = hasCustomEndpoint();
        this.endpoint = keepRoute ? endpoint.trim() : DEFAULT_ENDPOINT;
        if (!keepRoute) {
            this.model = DEFAULT_MODEL;
        }
        this.language = getDefaultSystemLanguage();
        this.prompt = DEFAULT_PROMPT;
        this.silenceTimeoutMs = DEFAULT_SILENCE_TIMEOUT_MS;
        this.autoLanguage = DEFAULT_AUTO_LANGUAGE;
        this.soundEffectsEnabled = DEFAULT_SOUND_EFFECTS_ENABLED;
        this.earconVolume = DEFAULT_EARCON_VOLUME;
        this.autoStopTimeoutMs = DEFAULT_AUTO_STOP_TIMEOUT_MS;
        this.audioDuckingEnabled = DEFAULT_AUDIO_DUCKING_ENABLED;
        this.copyToClipboard = DEFAULT_COPY_TO_CLIPBOARD;
        this.nativePreview = DEFAULT_NATIVE_PREVIEW;
        this.diagnosticRecording = DEFAULT_DIAGNOSTIC_RECORDING;
        com.nitro.swiftkeywhisper.audio.VadTuning d = com.nitro.swiftkeywhisper.audio.VadTuning.defaults();
        this.vadOnsetThreshold = d.onsetThreshold;
        this.vadMinSpeechMs = d.minSpeechMs;
        this.vadNoiseGateDbfs = d.noiseGateDbfs;
        clearContext();
    }
}
