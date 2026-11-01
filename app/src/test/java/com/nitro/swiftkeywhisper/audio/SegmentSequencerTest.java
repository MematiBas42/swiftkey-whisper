package com.nitro.swiftkeywhisper.audio;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SegmentSequencerTest {
    private List<String> emitted;
    private SegmentSequencer sequencer;

    @Before
    public void setUp() {
        emitted = Collections.synchronizedList(new ArrayList<>());
        sequencer = new SegmentSequencer(emitted::add);
    }

    @Test
    public void inOrderCompletionEmitsImmediately() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(a, "bir");
        assertEquals(List.of("bir"), emitted);
        sequencer.complete(b, "iki");
        assertEquals(List.of("bir", "iki"), emitted);
    }

    @Test
    public void outOfOrderCompletionIsHeldUntilPredecessorArrives() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(b, "iki");
        assertTrue("ikinci cümle birinciden önce yazılmamalı", emitted.isEmpty());
        sequencer.complete(a, "bir");
        assertEquals(List.of("bir", "iki"), emitted);
    }

    @Test
    public void failedSegmentReleasesFollowingOnes() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(b, "iki");
        sequencer.fail(a);
        assertEquals(List.of("iki"), emitted);
    }

    @Test
    public void emptyTextSlotIsSkippedWithoutBlocking() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(a, "   ");
        sequencer.complete(b, "iki");
        assertEquals(List.of("iki"), emitted);
    }

    @Test
    public void flushCompletedEmitsReadyOnesInOrderAndDropsLateArrivals() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        int c = sequencer.reserve();
        sequencer.complete(c, "uc");
        sequencer.complete(b, "iki");
        assertTrue(emitted.isEmpty());

        sequencer.flushCompleted();
        assertEquals(List.of("iki", "uc"), emitted);

        sequencer.complete(a, "gec-gelen");
        assertEquals("flush sonrası gelen yok sayılmalı", List.of("iki", "uc"), emitted);
    }

    @Test
    public void resetDropsStaleSegmentsFromPreviousSession() {
        int a = sequencer.reserve();
        sequencer.reset();
        sequencer.complete(a, "eski-oturum");
        assertTrue(emitted.isEmpty());

        int b = sequencer.reserve();
        sequencer.complete(b, "yeni");
        assertEquals(List.of("yeni"), emitted);
    }

    @Test
    public void duplicateCompletionIsIgnored() {
        int a = sequencer.reserve();
        sequencer.complete(a, "bir");
        sequencer.complete(a, "bir-tekrar");
        assertEquals(List.of("bir"), emitted);
    }

    @Test
    public void concurrentRandomCompletionStillEmitsInOrder() throws Exception {
        final int n = 200;
        int[] seqs = new int[n];
        for (int i = 0; i < n; i++) {
            seqs[i] = sequencer.reserve();
        }
        List<Integer> shuffled = new ArrayList<>();
        for (int i = 0; i < n; i++) shuffled.add(i);
        Collections.shuffle(shuffled, new java.util.Random(42));

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch done = new CountDownLatch(n);
        for (int idx : shuffled) {
            pool.execute(() -> {
                sequencer.complete(seqs[idx], "s" + idx);
                done.countDown();
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(n, emitted.size());
        for (int i = 0; i < n; i++) {
            assertEquals("s" + i, emitted.get(i));
        }
    }

    @Test
    public void overlappingConsecutiveSegmentsAreDeduplicatedOnEmit() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(a, "Şimdilik bu sistemi kurmaya çalışalım ilk basış");
        sequencer.complete(b, "İlk basış kamerayı ısıtsın.");
        assertEquals(List.of("Şimdilik bu sistemi kurmaya çalışalım ilk basış", "Kamerayı ısıtsın."), emitted);
    }

    @Test
    public void fullyDuplicatedSecondSegmentIsNotEmitted() {
        int a = sequencer.reserve();
        int b = sequencer.reserve();
        sequencer.complete(a, "plana başla");
        sequencer.complete(b, "plana başla");
        assertEquals(List.of("plana başla"), emitted);
    }
}
