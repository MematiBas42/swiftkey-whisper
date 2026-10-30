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

    @Test
    public void testIsRetryableError() {
        // Transient network & timeout errors
        assertTrue(AudioRecorderManager.isRetryableError("Network error: Read timed out"));
        assertTrue(AudioRecorderManager.isRetryableError("Network error: timeout"));
        assertTrue(AudioRecorderManager.isRetryableError("Network error: failed to connect to api.groq.com"));
        assertTrue(AudioRecorderManager.isRetryableError("Network error: Connection reset by peer"));
        assertTrue(AudioRecorderManager.isRetryableError("Network error: java.net.UnknownHostException"));

        // Rate limit & transient HTTP status codes
        assertTrue(AudioRecorderManager.isRetryableError("Rate limit exceeded: 429 Too Many Requests"));
        assertTrue(AudioRecorderManager.isRetryableError("API error 500: Internal Server Error"));
        assertTrue(AudioRecorderManager.isRetryableError("API error 502: Bad Gateway"));
        assertTrue(AudioRecorderManager.isRetryableError("API error 503: Service Unavailable"));
        assertTrue(AudioRecorderManager.isRetryableError("API error 504: Gateway Timeout"));

        // Non-retryable errors
        assertFalse(AudioRecorderManager.isRetryableError("API error 401: Invalid API Key"));
        assertFalse(AudioRecorderManager.isRetryableError("API error 400: Audio format unsupported"));
        assertFalse(AudioRecorderManager.isRetryableError("API error 404: Not Found"));
        assertFalse(AudioRecorderManager.isRetryableError(null));
        assertFalse(AudioRecorderManager.isRetryableError(""));
    }

    @Test
    public void testGetRetryDelayMs() {
        assertEquals(400, AudioRecorderManager.getRetryDelayMs(1));
        assertEquals(800, AudioRecorderManager.getRetryDelayMs(2));
        assertEquals(1200, AudioRecorderManager.getRetryDelayMs(3));
        assertEquals(1200, AudioRecorderManager.getRetryDelayMs(4)); // Capped at 1200ms
    }
}
