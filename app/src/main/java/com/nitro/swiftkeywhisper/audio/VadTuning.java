package com.nitro.swiftkeywhisper.audio;

/**
 * User-tunable speech detection parameters (Advanced settings). Pure Java, unit tested.
 * Defaults reproduce the shipped detector exactly; every value is clamped to a safe range.
 */
public final class VadTuning {
    public static final float DEFAULT_ONSET = 0.70f;
    public static final float MIN_ONSET = 0.50f;
    public static final float MAX_ONSET = 0.95f;

    public static final int DEFAULT_MIN_SPEECH_MS = 160;
    public static final int MIN_SPEECH_MS_FLOOR = 96;
    public static final int MIN_SPEECH_MS_CEIL = 480;

    /** At or below this value the noise gate is off. */
    public static final int GATE_OFF_DBFS = -75;
    public static final int GATE_MAX_DBFS = -30;

    // Hysteresis below the onset threshold (shipped: 0.70 -> 0.58 ... 0.68).
    private static final float EXIT_MIN_OFFSET = 0.12f;
    private static final float EXIT_MAX_OFFSET = 0.02f;

    private static final int FRAME_MS = 32;
    private static final int BASE_PRE_ROLL_MS = 500;
    /** Audio kept before the first voiced frame so soft word starts survive (trimmer later keeps ~100 ms). */
    private static final int LEAD_MS = 300;

    public final float onsetThreshold;
    public final int minSpeechMs;
    public final int noiseGateDbfs;

    public VadTuning(float onsetThreshold, int minSpeechMs, int noiseGateDbfs) {
        this.onsetThreshold = clamp(onsetThreshold, MIN_ONSET, MAX_ONSET);
        this.minSpeechMs = Math.max(MIN_SPEECH_MS_FLOOR, Math.min(MIN_SPEECH_MS_CEIL, minSpeechMs));
        this.noiseGateDbfs = Math.max(GATE_OFF_DBFS, Math.min(GATE_MAX_DBFS, noiseGateDbfs));
    }

    public static VadTuning defaults() {
        return new VadTuning(DEFAULT_ONSET, DEFAULT_MIN_SPEECH_MS, GATE_OFF_DBFS);
    }

    public float minExitThreshold() {
        return round2(onsetThreshold - EXIT_MIN_OFFSET);
    }

    public float maxExitThreshold() {
        return round2(onsetThreshold - EXIT_MAX_OFFSET);
    }

    /** Consecutive speech frames required before onset fires (onset fires on the next one). */
    public int debounceFrames() {
        return Math.max(1, minSpeechMs / FRAME_MS);
    }

    /** Pre-roll prepended at onset: always reaches LEAD_MS before the first voiced frame. */
    public int preRollMs() {
        return Math.max(BASE_PRE_ROLL_MS, (debounceFrames() + 1) * FRAME_MS + LEAD_MS);
    }

    public boolean gateEnabled() {
        return noiseGateDbfs > GATE_OFF_DBFS;
    }

    /** Whether a frame is loud enough to count toward speech onset. */
    public boolean passesGate(float frameDbfs) {
        return !gateEnabled() || frameDbfs >= noiseGateDbfs;
    }

    /** RMS level of 16-bit little-endian PCM in dBFS (full-scale square wave = 0 dB, silence <= -90). */
    public static float frameDbfs(byte[] pcm, int offset, int length) {
        int samples = length / 2;
        if (pcm == null || samples <= 0) {
            return -90f;
        }
        double sum = 0;
        for (int i = 0; i < samples; i++) {
            int idx = offset + i * 2;
            short s = (short) ((pcm[idx] & 0xFF) | (pcm[idx + 1] << 8));
            sum += (double) s * s;
        }
        double rms = Math.sqrt(sum / samples) / 32768.0;
        if (rms <= 0.0000316) { // -90 dB
            return -90f;
        }
        return (float) (20.0 * Math.log10(rms));
    }

    public static String onsetProfile(float onset) {
        if (onset < 0.65f) return "(Sensitive)";
        if (onset <= 0.75f) return "(Balanced / Recommended)";
        return "(Strict)";
    }

    @Override
    public String toString() {
        return "onset=" + onsetThreshold + " exit=" + minExitThreshold() + ".." + maxExitThreshold()
                + " minSpeech=" + minSpeechMs + "ms preRoll=" + preRollMs() + "ms gate="
                + (gateEnabled() ? noiseGateDbfs + "dBFS" : "off");
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) return DEFAULT_ONSET;
        return Math.max(lo, Math.min(hi, v));
    }

    private static float round2(float v) {
        return Math.round(v * 100f) / 100f;
    }
}
