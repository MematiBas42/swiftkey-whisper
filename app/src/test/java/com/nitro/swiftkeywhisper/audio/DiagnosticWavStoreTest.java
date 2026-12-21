package com.nitro.swiftkeywhisper.audio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

import static org.junit.Assert.*;

public class DiagnosticWavStoreTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void savesExactBytesUnderGivenName() throws Exception {
        File dir = new File(tmp.getRoot(), "diag");
        DiagnosticWavStore store = new DiagnosticWavStore(dir, 5);
        byte[] wav = new byte[]{1, 2, 3, 4};
        File f = store.save("seg_0000000000001_s1_q0.wav", wav);
        assertNotNull(f);
        assertArrayEquals(wav, Files.readAllBytes(f.toPath()));
    }

    @Test
    public void keepsOnlyNewestNFilesByName() {
        File dir = new File(tmp.getRoot(), "diag");
        DiagnosticWavStore store = new DiagnosticWavStore(dir, 3);
        for (int i = 1; i <= 6; i++) {
            store.save(String.format("seg_%013d_s1_q%d.wav", i, i), new byte[]{(byte) i});
        }
        String[] names = dir.list();
        Arrays.sort(names);
        assertEquals(3, names.length);
        assertEquals("seg_0000000000004_s1_q4.wav", names[0]);
        assertEquals("seg_0000000000006_s1_q6.wav", names[2]);
    }

    @Test
    public void neverThrowsWhenDirectoryIsNotWritable() throws Exception {
        File blocker = tmp.newFile("not-a-dir");
        DiagnosticWavStore store = new DiagnosticWavStore(new File(blocker, "sub"), 5);
        assertNull(store.save("x.wav", new byte[]{1}));
    }

    @Test
    public void disabledPolicyWipesStoredRecordingsAndWritesNothing() throws Exception {
        File dir = java.nio.file.Files.createTempDirectory("diagoff").toFile();
        DiagnosticWavStore store = new DiagnosticWavStore(dir, 5);
        store.save("a.wav", new byte[]{1});
        store.save("b.wav", new byte[]{2});
        assertNull("off: no store handed to the recorder",
                AudioRecorderManager.diagnosticStoreFor(store, false));
        String[] left = dir.list();
        assertTrue("off: existing recordings deleted", left == null || left.length == 0);
        assertSame(store, AudioRecorderManager.diagnosticStoreFor(store, true));
    }

    @Test
    public void nullInputsAreIgnored() {
        DiagnosticWavStore store = new DiagnosticWavStore(new File(tmp.getRoot(), "d"), 5);
        assertNull(store.save(null, new byte[]{1}));
        assertNull(store.save("x.wav", null));
    }
}
