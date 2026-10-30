package com.nitro.swiftkeywhisper.audio;

import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class AudioRecorderManagerTest {
    private AudioRecorderManager manager;

    @Before
    public void setUp() {
        manager = AudioRecorderManager.getInstance();
        manager.cancel();
    }

    @Test
    public void testInitialState() {
        assertNotNull(manager);
        assertFalse(manager.isRecording());
        assertFalse(manager.isSpeaking());
        assertEquals(0, manager.getInFlightSegmentsCount());
        assertFalse(manager.isAwaitingDrain());
    }

    @Test
    public void testInFlightSegmentsDrainLifecycle() {
        int sessionId = manager.getSessionId();

        // Simulate 2 sentence segments submitted while speaking
        manager.incrementInFlightSegments();
        manager.incrementInFlightSegments();
        assertEquals(2, manager.getInFlightSegmentsCount());

        // Simulate stopListening called with segments in flight -> triggers awaiting drain
        manager.setAwaitingDrain(true);
        assertTrue(manager.isAwaitingDrain());

        // First segment finishes -> remaining is 1, still awaiting drain
        manager.onSegmentFinished(sessionId);
        assertEquals(1, manager.getInFlightSegmentsCount());
        assertTrue(manager.isAwaitingDrain());

        // Second segment finishes -> remaining is 0, drain completes, awaiting drain cleared
        manager.onSegmentFinished(sessionId);
        assertEquals(0, manager.getInFlightSegmentsCount());
        assertFalse(manager.isAwaitingDrain());
    }

    @Test
    public void testCancelClearsDrainState() {
        manager.incrementInFlightSegments();
        manager.setAwaitingDrain(true);
        assertTrue(manager.isAwaitingDrain());
        assertEquals(1, manager.getInFlightSegmentsCount());

        // Cancel must immediately reset drain state and counter
        manager.cancel();
        assertFalse(manager.isAwaitingDrain());
        assertEquals(0, manager.getInFlightSegmentsCount());
    }

    @Test
    public void testStaleSessionSegmentDrop() {
        int oldSessionId = manager.getSessionId();
        manager.incrementInFlightSegments();

        // Increment session epoch by cancelling
        manager.cancel();
        int newSessionId = manager.getSessionId();
        assertNotEquals(oldSessionId, newSessionId);

        // Segment callback from old session should not decrement new session's counter
        manager.onSegmentFinished(oldSessionId);
        assertEquals(0, manager.getInFlightSegmentsCount());
    }

    @Test
    public void testMultipleSegmentsDrainWithStopListeningWhenIdle() {
        int sessionId = manager.getSessionId();
        assertEquals(0, manager.getInFlightSegmentsCount());

        // When no segments are in flight, deliverFinalResults is immediate
        manager.deliverFinalResults(sessionId, "");
        assertFalse(manager.isAwaitingDrain());
        assertEquals(0, manager.getInFlightSegmentsCount());
    }
}
