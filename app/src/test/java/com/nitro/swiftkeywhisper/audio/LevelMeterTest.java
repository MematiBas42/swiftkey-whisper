package com.nitro.swiftkeywhisper.audio;

import org.junit.Test;

import static org.junit.Assert.*;

public class LevelMeterTest {
    private static byte[] tone(int amplitude, int samples) {
        byte[] b = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short s = (short) (i % 2 == 0 ? amplitude : -amplitude);
            b[i * 2] = (byte) (s & 0xFF);
            b[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return b;
    }

    @Test
    public void startupZerosAndWarmupDoNotBecomeTheRoomFloor() {
        LevelMeter m = new LevelMeter(16000);
        byte[] zeros = new byte[1024];
        for (int i = 0; i < 5; i++) m.add(zeros, zeros.length);          // mic startup: digital silence
        byte[] room = tone(33, 512);                                      // ~ -60 dBFS
        for (int i = 0; i < 20; i++) m.add(room, room.length);
        byte[] voice = tone(3277, 512);                                   // ~ -20 dBFS
        m.add(voice, voice.length);
        assertEquals(-60f, m.floorDbfs(), 0.5f);
        assertEquals(-20f, m.peakDbfs(), 0.5f);
        assertTrue(m.hasFloor());
    }

    @Test
    public void noFloorUntilRealAudioAfterWarmup() {
        LevelMeter m = new LevelMeter(16000);
        byte[] room = tone(33, 512);
        m.add(room, room.length); // 32 ms only, still warming up
        assertFalse(m.hasFloor());
    }
}
