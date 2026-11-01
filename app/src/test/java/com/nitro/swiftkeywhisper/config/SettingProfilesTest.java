package com.nitro.swiftkeywhisper.config;

import org.junit.Test;

import static org.junit.Assert.*;

public class SettingProfilesTest {
    @Test
    public void silenceProfileBoundaries() {
        assertEquals("(Ultra Fast)", SettingProfiles.silenceProfile(300));
        assertEquals("(Ultra Fast)", SettingProfiles.silenceProfile(600));
        assertEquals("(Balanced / Recommended)", SettingProfiles.silenceProfile(650));
        assertEquals("(Balanced / Recommended)", SettingProfiles.silenceProfile(1000));
        assertEquals("(Balanced / Recommended)", SettingProfiles.silenceProfile(1200));
        assertEquals("(Long Sentence)", SettingProfiles.silenceProfile(1250));
        assertEquals("(Long Sentence)", SettingProfiles.silenceProfile(3000));
    }

    @Test
    public void autoStopProfileBoundaries() {
        assertEquals("(Ultra Fast)", SettingProfiles.autoStopProfile(250));
        assertEquals("(Ultra Fast)", SettingProfiles.autoStopProfile(1000));
        assertEquals("(Recommended)", SettingProfiles.autoStopProfile(1250));
        assertEquals("(Recommended)", SettingProfiles.autoStopProfile(3000));
        assertEquals("(Recommended)", SettingProfiles.autoStopProfile(3500));
        assertEquals("(Patient)", SettingProfiles.autoStopProfile(3750));
        assertEquals("(Patient)", SettingProfiles.autoStopProfile(5000));
    }

    @Test
    public void promptWarningRecommendsLeavingItEmptyUnlessEssential() {
        String w = SettingProfiles.PROMPT_WARNING.toLowerCase();
        assertTrue(w.contains("empty"));
        assertTrue(w.contains("unless essential"));
        assertTrue("düzeltmeleri tekrar etme riski anlatılmalı", w.contains("repeat"));
        assertTrue(w.contains("wrong"));
    }

    @Test
    public void streamingWarningMentionsInefficiencyAndRateLimits() {
        String w = SettingProfiles.STREAMING_WARNING.toLowerCase();
        assertTrue(w.contains("not efficient"));
        assertTrue(w.contains("rate limit"));
    }
}
