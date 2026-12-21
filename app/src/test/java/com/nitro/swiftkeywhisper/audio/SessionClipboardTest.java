package com.nitro.swiftkeywhisper.audio;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** One clipboard entry per finished dictation session; never on cancel, blank text or secret fields. */
public class SessionClipboardTest {

    private final List<String> copied = new ArrayList<>();
    private final SessionClipboard clip = new SessionClipboard(copied::add);

    @Test
    public void finishedSessionIsCopiedOnceAsOneEntry() {
        clip.begin(true, false);
        clip.append("Merhaba, bugün hava çok güzel.");
        clip.append("Yarın görüşürüz.");
        clip.finish();
        clip.finish();
        assertEquals(1, copied.size());
        assertEquals("Merhaba, bugün hava çok güzel. Yarın görüşürüz.", copied.get(0));
    }

    @Test
    public void cancelledSessionIsNotCopied() {
        clip.begin(true, false);
        clip.append("vazgeçtim");
        clip.discard();
        clip.finish();
        assertTrue(copied.isEmpty());
    }

    @Test
    public void blankSessionIsNotCopied() {
        clip.begin(true, false);
        clip.append("  ");
        clip.append(null);
        clip.finish();
        assertTrue(copied.isEmpty());
    }

    @Test
    public void disabledOrSensitiveSessionIsNotCopied() {
        clip.begin(false, false);
        clip.append("metin");
        clip.finish();
        clip.begin(true, true);
        clip.append("gizli");
        clip.finish();
        assertTrue(copied.isEmpty());
    }

    @Test
    public void newSessionStartsClean() {
        clip.begin(true, false);
        clip.append("eski");
        clip.begin(true, false);
        clip.append("yeni");
        clip.finish();
        assertEquals("yeni", copied.get(0));
    }

    @Test
    public void sinkFailureNeverPropagates() {
        SessionClipboard broken = new SessionClipboard(t -> { throw new IllegalStateException("no clipboard"); });
        broken.begin(true, false);
        broken.append("metin");
        broken.finish();
    }

    @Test
    public void passwordAndIncognitoFieldsAreSensitive() {
        assertTrue(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0));
        assertTrue(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0));
        assertTrue(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0));
        assertTrue(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0));
        assertTrue(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING));
        assertFalse(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 0));
        assertFalse(SessionClipboard.isSensitiveField(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 0));
    }
}
