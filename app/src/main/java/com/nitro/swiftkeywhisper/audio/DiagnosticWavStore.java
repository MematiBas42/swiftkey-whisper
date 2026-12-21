package com.nitro.swiftkeywhisper.audio;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/**
 * Keeps the last N WAV payloads sent to Whisper so a truncated/duplicated transcription can be
 * analysed against the real audio. Best effort: never throws, never blocks the caller on errors.
 * Files are named so that lexicographic order equals chronological order.
 */
final class DiagnosticWavStore {
    private final File dir;
    private final int keep;

    DiagnosticWavStore(File dir, int keep) {
        this.dir = dir;
        this.keep = Math.max(1, keep);
    }

    /** @return the written file, or null if nothing was written. */
    File save(String name, byte[] wav) {
        if (name == null || wav == null) {
            return null;
        }
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return null;
            }
            File out = new File(dir, name);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(wav);
            }
            prune();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Delete every stored recording (diagnostics turned off). Best effort, never throws. */
    void clear() {
        try {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void prune() {
        String[] names = dir.list();
        if (names == null || names.length <= keep) {
            return;
        }
        Arrays.sort(names);
        for (int i = 0; i < names.length - keep; i++) {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, names[i]).delete();
        }
    }
}
