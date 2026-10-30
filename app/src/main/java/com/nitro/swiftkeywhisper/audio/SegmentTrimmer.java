package com.nitro.swiftkeywhisper.audio;

import java.util.Arrays;

/**
 * Energy-based trim of a captured speech segment (16-bit little-endian mono PCM).
 *
 * Keeps ~100 ms before the first voiced audio and ~500 ms after the last voiced audio and drops the
 * rest. Field evidence: Whisper large-v3 at temperature 0 hallucinates a leading filler word
 * ("bu") when the clip carries a long silent tail / silent lead, while an over-eager fixed trim can
 * cut soft last words. Trimming by measured energy keeps soft words (they sit well above the
 * noise floor) and removes only real silence. Pure Java, no Android dependency.
 */
final class SegmentTrimmer {
    private static final int FRAME_MS = 20;
    private static final int LEAD_KEEP_MS = 100;
    private static final int TAIL_KEEP_MS = 500;
    private static final double FLOOR_PERCENTILE = 0.10;
    private static final double FLOOR_MULTIPLIER = 2.0;
    private static final double MIN_THRESHOLD_RMS = 100.0;

    private SegmentTrimmer() {}

    static byte[] trim(byte[] pcm, int sampleRate) {
        if (pcm == null) {
            return null;
        }
        final int frameSamples = sampleRate * FRAME_MS / 1000;
        final int frameBytes = frameSamples * 2;
        final int frames = pcm.length / frameBytes;
        if (frames < 4) {
            return pcm;
        }

        double[] rms = new double[frames];
        for (int f = 0; f < frames; f++) {
            long sumSq = 0;
            int base = f * frameBytes;
            for (int i = 0; i < frameSamples; i++) {
                int lo = pcm[base + 2 * i] & 0xFF;
                int hi = pcm[base + 2 * i + 1];
                int s = (hi << 8) | lo; // sign-extended 16-bit
                sumSq += (long) s * s;
            }
            rms[f] = Math.sqrt((double) sumSq / frameSamples);
        }

        double[] sorted = rms.clone();
        Arrays.sort(sorted);
        double floor = sorted[(int) Math.min(frames - 1, Math.floor(frames * FLOOR_PERCENTILE))];
        double threshold = Math.max(floor * FLOOR_MULTIPLIER, MIN_THRESHOLD_RMS);

        // Voiced = two consecutive frames above threshold (rejects single clicks / lip smacks).
        int first = -1;
        int last = -1;
        for (int f = 0; f + 1 < frames; f++) {
            if (rms[f] >= threshold && rms[f + 1] >= threshold) {
                if (first < 0) {
                    first = f;
                }
                last = f + 1;
            }
        }
        if (first < 0) {
            return pcm; // no clear speech: leave untouched, never destroy audio
        }

        int startFrame = Math.max(0, first - LEAD_KEEP_MS / FRAME_MS);
        int startByte = startFrame * frameBytes;
        long endByteLong = (long) (last + 1) * frameBytes + (long) (TAIL_KEEP_MS / FRAME_MS) * frameBytes;
        int endByte = (int) Math.min(pcm.length, endByteLong);

        if (startByte == 0 && endByte == pcm.length) {
            return pcm;
        }
        return Arrays.copyOfRange(pcm, startByte, endByte);
    }
}
