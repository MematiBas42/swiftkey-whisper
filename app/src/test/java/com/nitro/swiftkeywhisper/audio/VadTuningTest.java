package com.nitro.swiftkeywhisper.audio;

import org.junit.Test;

import static org.junit.Assert.*;

public class VadTuningTest {
    private static final int FRAME_MS = 32;

    @Test
    public void defaultsReproduceTheShippedDetectorExactly() {
        VadTuning t = VadTuning.defaults();
        assertEquals(0.70f, t.onsetThreshold, 1e-6);
        assertEquals(0.58f, t.minExitThreshold(), 1e-6);
        assertEquals(0.68f, t.maxExitThreshold(), 1e-6);
        assertEquals(5, t.debounceFrames());
        assertEquals(500, t.preRollMs());
        assertFalse("noise gate is off by default", t.gateEnabled());
    }

    @Test
    public void exitThresholdsFollowOnsetKeepingHysteresis() {
        VadTuning t = new VadTuning(0.85f, 160, VadTuning.GATE_OFF_DBFS);
        assertEquals(0.73f, t.minExitThreshold(), 1e-6);
        assertEquals(0.83f, t.maxExitThreshold(), 1e-6);
        assertTrue(t.maxExitThreshold() < t.onsetThreshold);
    }

    @Test
    public void valuesAreClampedToSafeRanges() {
        VadTuning lo = new VadTuning(0.1f, 0, -200);
        assertEquals(VadTuning.MIN_ONSET, lo.onsetThreshold, 1e-6);
        assertEquals(VadTuning.MIN_SPEECH_MS_FLOOR, lo.minSpeechMs);
        assertFalse(lo.gateEnabled());
        VadTuning hi = new VadTuning(1.5f, 5000, 0);
        assertEquals(VadTuning.MAX_ONSET, hi.onsetThreshold, 1e-6);
        assertEquals(VadTuning.MIN_SPEECH_MS_CEIL, hi.minSpeechMs);
        assertEquals(VadTuning.GATE_MAX_DBFS, hi.noiseGateDbfs);
    }

    @Test
    public void preRollAlwaysCoversDetectionDelayPlusLead() {
        // Word beginnings must never be cut: onset fires after (debounce+1) frames, pre-roll must reach back
        // at least 300 ms before the first voiced frame for every selectable minimum speech length.
        for (int ms = VadTuning.MIN_SPEECH_MS_FLOOR; ms <= VadTuning.MIN_SPEECH_MS_CEIL; ms += FRAME_MS) {
            VadTuning t = new VadTuning(0.7f, ms, VadTuning.GATE_OFF_DBFS);
            int detectionDelayMs = (t.debounceFrames() + 1) * FRAME_MS;
            assertTrue("minSpeech " + ms, t.preRollMs() - detectionDelayMs >= 300);
        }
    }

    @Test
    public void gateOnlyBlocksQuietFramesWhenEnabled() {
        VadTuning off = VadTuning.defaults();
        assertTrue(off.passesGate(-90f));
        VadTuning on = new VadTuning(0.7f, 160, -45);
        assertFalse(on.passesGate(-50f));
        assertTrue(on.passesGate(-45f));
        assertTrue(on.passesGate(-20f));
    }

    @Test
    public void dbfsOfKnownSignals() {
        byte[] silence = new byte[1024];
        assertTrue(VadTuning.frameDbfs(silence, 0, silence.length) <= -90f);
        byte[] full = new byte[1024];
        for (int i = 0; i < full.length; i += 2) {
            short s = (short) ((i / 2) % 2 == 0 ? 32767 : -32768);
            full[i] = (byte) (s & 0xFF);
            full[i + 1] = (byte) ((s >> 8) & 0xFF);
        }
        assertEquals(0f, VadTuning.frameDbfs(full, 0, full.length), 0.1f);
        byte[] tenth = new byte[1024];
        for (int i = 0; i < tenth.length; i += 2) {
            short s = (short) ((i / 2) % 2 == 0 ? 3277 : -3277);
            tenth[i] = (byte) (s & 0xFF);
            tenth[i + 1] = (byte) ((s >> 8) & 0xFF);
        }
        assertEquals(-20f, VadTuning.frameDbfs(tenth, 0, tenth.length), 0.1f);
    }

    @Test
    public void sensitivityLabels() {
        assertEquals("(Sensitive)", VadTuning.onsetProfile(0.55f));
        assertEquals("(Balanced / Recommended)", VadTuning.onsetProfile(0.70f));
        assertEquals("(Strict)", VadTuning.onsetProfile(0.85f));
    }
}
