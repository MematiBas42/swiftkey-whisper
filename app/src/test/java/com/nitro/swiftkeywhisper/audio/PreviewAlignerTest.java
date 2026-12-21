package com.nitro.swiftkeywhisper.audio;

import org.junit.Test;

import static org.junit.Assert.*;

/** Native (Google) live text vs Whisper sentence segments: what is on screen and what is the fallback. */
public class PreviewAlignerTest {

    @Test
    public void previewFollowsNativePartials() {
        PreviewAligner a = new PreviewAligner();
        assertEquals("", a.previewText());
        a.onNativePartial("Merhaba");
        assertEquals("Merhaba", a.previewText());
        a.onNativePartial("Merhaba Bugün hava");
        assertEquals("Merhaba Bugün hava", a.previewText());
    }

    @Test
    public void boundaryReturnsSegmentTextAndClearsPreview() {
        PreviewAligner a = new PreviewAligner();
        a.onNativePartial("Merhaba Bugün hava çok");
        assertEquals("Merhaba Bugün hava çok", a.markBoundary());
        assertEquals("", a.previewText());
    }

    @Test
    public void nativeSegmentFinalAfterBoundaryDoesNotLeakOldWords() {
        PreviewAligner a = new PreviewAligner();
        a.onNativePartial("Merhaba Bugün hava çok güzel");
        a.markBoundary();
        a.onNativeSegment("Merhaba Bugün hava çok güzel");
        assertEquals("", a.previewText());
        a.onNativePartial(" Yarın sabah");
        assertEquals("Yarın sabah", a.previewText());
        assertEquals("Yarın sabah", a.markBoundary());
    }

    @Test
    public void nativeSegmentEndingBeforeBoundaryStaysInSameWhisperSegment() {
        PreviewAligner a = new PreviewAligner();
        a.onNativePartial("bir iki");
        a.onNativeSegment("bir iki");
        a.onNativePartial(" üç");
        assertEquals("bir iki üç", a.previewText());
        assertEquals("bir iki üç", a.markBoundary());
        a.onNativePartial(" üç dört");
        assertEquals("dört", a.previewText());
    }

    @Test
    public void emptyNativePartialKeepsCommittedText() {
        PreviewAligner a = new PreviewAligner();
        a.onNativeSegment("bir iki");
        a.onNativePartial("");
        assertEquals("bir iki", a.previewText());
    }

    @Test
    public void resetForgetsEverything() {
        PreviewAligner a = new PreviewAligner();
        a.onNativePartial("bir iki");
        a.markBoundary();
        a.reset();
        a.onNativePartial("üç");
        assertEquals("üç", a.previewText());
    }

    @Test
    public void whisperWinsAndNativeIsOnlyTheFallback() {
        assertEquals("Whisper metni.", PreviewAligner.pickFinal("Whisper metni.", "native metin"));
        assertEquals("native metin", PreviewAligner.pickFinal("", "native metin"));
        assertEquals("native metin", PreviewAligner.pickFinal(null, "native metin"));
        assertNull(PreviewAligner.pickFinal(null, null));
        assertEquals("", PreviewAligner.pickFinal("", "  "));
    }
}
