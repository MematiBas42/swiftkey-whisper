package com.nitro.swiftkeywhisper.audio;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Random;

import static org.junit.Assert.*;

public class SegmentTrimmerTest {
    private static final int SR = 16000;
    private static final int BYTES_PER_MS = SR * 2 / 1000; // 32

    private static void noise(ByteArrayOutputStream out, int ms, int amp, long seed) {
        Random r = new Random(seed);
        for (int i = 0; i < ms * SR / 1000; i++) {
            put(out, (short) (r.nextInt(2 * amp + 1) - amp));
        }
    }

    private static void tone(ByteArrayOutputStream out, int ms, int amp) {
        for (int i = 0; i < ms * SR / 1000; i++) {
            put(out, (short) (amp * Math.sin(2 * Math.PI * 220.0 * i / SR)));
        }
    }

    private static void put(ByteArrayOutputStream out, short s) {
        out.write(s & 0xFF);
        out.write((s >> 8) & 0xFF);
    }

    private static int ms(byte[] pcm) {
        return pcm.length / BYTES_PER_MS;
    }

    @Test
    public void keepsAboutHundredMsLeadAndFiveHundredMsTail() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        noise(o, 400, 100, 1);   // lead: noise floor (RMS ~58, like the device)
        tone(o, 1000, 3000);     // speech
        noise(o, 1500, 100, 2);  // long trailing silence
        byte[] out = SegmentTrimmer.trim(o.toByteArray(), SR);
        // 100 lead + 1000 speech + 500 tail, +-2 frames (20 ms each) of tolerance
        assertEquals(1600, ms(out), 60);
        assertTrue("sessizlik kısaltılmış olmalı", out.length < o.size());
    }

    @Test
    public void softTrailingWordIsKept() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        noise(o, 300, 80, 3);
        tone(o, 1000, 3000);     // loud words
        noise(o, 200, 80, 4);    // short pause
        tone(o, 300, 250);       // soft last word (RMS ~177, ~3x noise floor)
        noise(o, 1500, 80, 5);   // long silence
        byte[] out = SegmentTrimmer.trim(o.toByteArray(), SR);
        // must contain lead(100) + 1000 + 200 + 300 + tail(500)
        assertEquals(2100, ms(out), 60);
    }

    @Test
    public void allNoiseIsReturnedUnchanged() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        noise(o, 2000, 100, 6);
        byte[] in = o.toByteArray();
        assertArrayEquals(in, SegmentTrimmer.trim(in, SR));
    }

    @Test
    public void shortLeadAndShortTailAreNotExtended() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        noise(o, 40, 100, 7);    // lead shorter than 100 ms
        tone(o, 800, 3000);
        noise(o, 200, 100, 8);   // tail shorter than 500 ms
        byte[] in = o.toByteArray();
        assertArrayEquals(in, SegmentTrimmer.trim(in, SR));
    }

    @Test
    public void singleLoudClickInTailDoesNotExtendTail() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        noise(o, 300, 100, 9);
        tone(o, 1000, 3000);
        noise(o, 900, 100, 10);
        tone(o, 20, 3000);       // one-frame click (needs >= 2 consecutive voiced frames)
        noise(o, 900, 100, 11);
        byte[] out = SegmentTrimmer.trim(o.toByteArray(), SR);
        assertEquals(1600, ms(out), 60);
    }

    @Test
    public void emptyAndTinyInputsAreSafe() {
        assertEquals(0, SegmentTrimmer.trim(new byte[0], SR).length);
        byte[] tiny = new byte[]{1, 2, 3};
        assertArrayEquals(tiny, SegmentTrimmer.trim(tiny, SR));
        assertNull(SegmentTrimmer.trim(null, SR));
    }
}
