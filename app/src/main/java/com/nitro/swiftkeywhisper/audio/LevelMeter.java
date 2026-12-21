package com.nitro.swiftkeywhisper.audio;

/**
 * Room/voice level readout for the settings mic test (dBFS, same measure as the noise gate).
 * Ignores the first 300 ms and digital-silence buffers: AudioRecord returns zeros while starting,
 * which would otherwise report a bogus -90 dBFS room floor.
 */
public final class LevelMeter {
    private static final int WARMUP_MS = 300;
    private static final float DIGITAL_SILENCE_DBFS = -89.5f;

    private final int warmupBytes;
    private long seenBytes;
    private float lastDbfs = -90f;
    private float floorDbfs = Float.MAX_VALUE;
    private float peakDbfs = -90f;

    public LevelMeter(int sampleRate) {
        this.warmupBytes = sampleRate * 2 * WARMUP_MS / 1000;
    }

    public synchronized void add(byte[] pcm, int length) {
        if (pcm == null || length <= 1) return;
        lastDbfs = VadTuning.frameDbfs(pcm, 0, length);
        seenBytes += length;
        if (lastDbfs > peakDbfs) peakDbfs = lastDbfs;
        if (seenBytes > warmupBytes && lastDbfs > DIGITAL_SILENCE_DBFS && lastDbfs < floorDbfs) {
            floorDbfs = lastDbfs;
        }
    }

    public synchronized float lastDbfs() { return lastDbfs; }
    public synchronized float peakDbfs() { return peakDbfs; }
    public synchronized boolean hasFloor() { return floorDbfs != Float.MAX_VALUE; }
    public synchronized float floorDbfs() { return hasFloor() ? floorDbfs : -90f; }

    public synchronized String summary() {
        return String.format(java.util.Locale.US, "room %s dBFS, voice %.0f dBFS",
                hasFloor() ? String.format(java.util.Locale.US, "%.0f", floorDbfs) : "?", peakDbfs);
    }
}
