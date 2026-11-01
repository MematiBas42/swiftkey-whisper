package com.nitro.swiftkeywhisper.audio;

import org.junit.Test;
import static org.junit.Assert.*;

public class OverlapDeduplicatorTest {

    @Test
    public void testNullOrEmptyInputs() {
        assertEquals("test", OverlapDeduplicator.deduplicate(null, "test"));
        assertEquals("test", OverlapDeduplicator.deduplicate("", "test"));
        assertNull(OverlapDeduplicator.deduplicate("test", null));
        assertEquals("", OverlapDeduplicator.deduplicate("test", ""));
    }

    @Test
    public void testNoOverlap() {
        String prev = "merhaba dünya";
        String curr = "nasılsın iyi misin";
        assertEquals("nasılsın iyi misin", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testTwoWordOverlapCaseInsensitiveTurkish() {
        String prev = "Şimdilik bu sistemi kurmaya çalışalım ilk basış";
        String curr = "İlk basış kamerayı ısıtsın.";
        assertEquals("Kamerayı ısıtsın.", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testExactDuplicateSegment() {
        String prev = "plana başla";
        String curr = "plana başla";
        assertEquals("", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testMultiWordPrefixOverlap() {
        String prev = "bugün hava çok güzel";
        String curr = "Hava çok güzel ama biraz soğuk.";
        // "hava çok güzel" overlap = 3 words
        assertEquals("Ama biraz soğuk.", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testPunctuationInOverlap() {
        String prev = "Planı bir markdown dosyasına yaz, plana başla.";
        String curr = "Plana başla! Tekrar okuyup devam edeceğiz.";
        assertEquals("Tekrar okuyup devam edeceğiz.", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testNaturalSingleWordRepetitionPreserved() {
        // Natural speech: "kapıyı açtı. Açtı ama kimse yoktu."
        // k=1 with remaining tokens > 0 should NOT be stripped.
        String prev = "kapıyı açtı";
        String curr = "Açtı ama kimse yoktu.";
        assertEquals("Açtı ama kimse yoktu.", OverlapDeduplicator.deduplicate(prev, curr));
    }

    @Test
    public void testSingleWordFullSegmentEchoDeduplicated() {
        // Single word segment that is an exact echo of the last word:
        String prev = "toplantıyı bitir";
        String curr = "Bitir.";
        assertEquals("", OverlapDeduplicator.deduplicate(prev, curr));
    }
}
