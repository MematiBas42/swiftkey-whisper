package com.nitro.swiftkeywhisper.audio;

import java.util.Map;
import java.util.TreeMap;

/**
 * Delivers sentence-segment transcriptions in the order the user spoke them, even when the
 * parallel HTTP requests complete out of order (retry, latency spikes).
 *
 * Requests stay parallel (no added latency); only delivery is ordered. A failed or empty
 * segment releases its slot so later segments are never blocked. Pure Java, thread-safe.
 * The emitter is invoked while holding the lock to guarantee global ordering, so it must be
 * cheap and non-blocking (the caller posts to the main handler).
 */
final class SegmentSequencer {
    interface Emitter {
        void emit(String text);
    }

    private final Emitter emitter;
    private final Map<Integer, String> done = new TreeMap<>();
    private int nextToReserve = 0;
    private int nextToEmit = 0;
    private String lastEmittedText = null;

    SegmentSequencer(Emitter emitter) {
        this.emitter = emitter;
    }

    /** Reserve the next slot; call when a segment is dispatched. */
    synchronized int reserve() {
        return nextToReserve++;
    }

    /** Segment finished with a transcription (may be blank). */
    synchronized void complete(int seq, String text) {
        if (seq < nextToEmit || done.containsKey(seq)) {
            return;
        }
        done.put(seq, text);
        drainReady();
    }

    /** Segment permanently failed: release its slot without text. */
    synchronized void fail(int seq) {
        complete(seq, null);
    }

    /**
     * Session is closing (drain watchdog): emit everything already completed, in order, skipping
     * slots still pending. Pending segments arriving later are ignored.
     */
    synchronized void flushCompleted() {
        int last = nextToEmit - 1;
        for (Map.Entry<Integer, String> e : done.entrySet()) {
            emitIfText(e.getValue());
            last = e.getKey();
        }
        done.clear();
        nextToEmit = last + 1;
    }

    /** New or cancelled session: forget everything, ignore any still-pending older segments. */
    synchronized void reset() {
        done.clear();
        nextToEmit = nextToReserve;
        lastEmittedText = null;
    }

    private void drainReady() {
        while (done.containsKey(nextToEmit)) {
            emitIfText(done.remove(nextToEmit));
            nextToEmit++;
        }
    }

    private void emitIfText(String text) {
        if (text != null && !text.trim().isEmpty()) {
            String deduplicated = OverlapDeduplicator.deduplicate(lastEmittedText, text);
            if (deduplicated != null && !deduplicated.trim().isEmpty()) {
                lastEmittedText = deduplicated;
                emitter.emit(deduplicated);
            }
        }
    }
}
