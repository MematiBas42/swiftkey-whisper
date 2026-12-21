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
    public void userTapWhileRecordingFinishesSessionInsteadOfCancelling() {
        manager.setRecordingForTest(true);
        int sessionId = manager.getSessionId();

        assertTrue("tap must be consumed so SwiftKey does not turn it into cancel", manager.finishOnUserTap());

        assertFalse(manager.isRecording());
        assertEquals("finishing keeps the session (cancel would bump the epoch and drop the tail)",
                sessionId, manager.getSessionId());
    }

    @Test
    public void repeatTapRightAfterFinishingIsSwallowedNotCancel() {
        // stopListening can block the main thread ~0.4 s; a tap queued meanwhile must not become cancel.
        manager.setRecordingForTest(true);
        assertTrue(manager.finishOnUserTap(10_000L));
        assertTrue("repeat within debounce is consumed", manager.finishOnUserTap(10_000L + 500L));
        assertFalse("a later deliberate tap still reaches SwiftKey (cancel while transcribing)",
                manager.finishOnUserTap(10_000L + AudioRecorderManager.USER_TAP_DEBOUNCE_MS + 1));
    }

    @Test
    public void userTapWhenNotRecordingIsLeftToSwiftKey() {
        int sessionId = manager.getSessionId();
        assertFalse(manager.finishOnUserTap());
        assertEquals(sessionId, manager.getSessionId());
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

    @Test
    public void testDrainWatchdogBudgetCoversOneStalledAttemptPlusRetry() {
        // Sahadaki en kötü başarılı istek (soğuk bağlantı) ~2.3 sn. Bir takılan deneme
        // (okuma zaman aşımı) + ilk retry gecikmesi + soğuk başarılı retry watchdog'a sığmalı.
        long worstSuccessfulRetryMs = 2500L;
        long budget = com.nitro.swiftkeywhisper.network.WhisperClient.READ_TIMEOUT_MS
                + AudioRecorderManager.getRetryDelayMs(1)
                + worstSuccessfulRetryMs;
        assertTrue("watchdog bir takılma + retry'ı kapsamalı", AudioRecorderManager.DRAIN_WATCHDOG_MS >= budget);
        assertEquals(8000L, AudioRecorderManager.DRAIN_WATCHDOG_MS);
    }

    @Test
    public void testPrepareSegmentPcmDelegatesToEnergyTrim() {
        // Saf gürültü (konuşma yok) değiştirilmeden döner; ayrıntılar SegmentTrimmerTest'te.
        java.util.Random r = new java.util.Random(1);
        byte[] pcm = new byte[64_000];
        for (int i = 0; i < pcm.length; i += 2) {
            short s = (short) (r.nextInt(201) - 100);
            pcm[i] = (byte) (s & 0xFF);
            pcm[i + 1] = (byte) ((s >> 8) & 0xFF);
        }
        assertArrayEquals(pcm, AudioRecorderManager.prepareSegmentPcm(pcm));
    }

    @Test
    public void testIsFatalReadResult() {
        assertTrue(AudioRecorderManager.isFatalReadResult(-1));  // ERROR
        assertTrue(AudioRecorderManager.isFatalReadResult(-2));  // ERROR_BAD_VALUE
        assertTrue(AudioRecorderManager.isFatalReadResult(-3));  // ERROR_INVALID_OPERATION
        assertTrue(AudioRecorderManager.isFatalReadResult(-6));  // ERROR_DEAD_OBJECT
        assertFalse(AudioRecorderManager.isFatalReadResult(0));
        assertFalse(AudioRecorderManager.isFatalReadResult(640));
    }

    @Test
    public void testSpeechOnsetGatedWhenInFlightSegmentsExist() {
        int sessionId = manager.getSessionId();
        manager.setRecordingForTest(true);
        manager.incrementInFlightSegments();
        assertEquals(1, manager.getInFlightSegmentsCount());

        manager.handleSpeechOnsetForTest(sessionId);

        // Recording & speech active locally, but SwiftKey onset is gated
        assertTrue(manager.isSpeaking());
        assertTrue(manager.hasPendingSpeechOnset());
        assertFalse(manager.isSwiftKeySpeaking());
    }

    @Test
    public void testSpeechOnsetReleasedWhenInFlightDrains() {
        int sessionId = manager.getSessionId();
        manager.setRecordingForTest(true);
        manager.incrementInFlightSegments();
        manager.handleSpeechOnsetForTest(sessionId);

        assertTrue(manager.hasPendingSpeechOnset());
        assertFalse(manager.isSwiftKeySpeaking());

        // Segment completes -> in-flight drains to 0 -> queued onset is released to SwiftKey
        manager.onSegmentFinished(sessionId);

        assertEquals(0, manager.getInFlightSegmentsCount());
        assertFalse(manager.hasPendingSpeechOnset());
        assertTrue(manager.isSwiftKeySpeaking());
    }

    @Test
    public void testSpeechOffsetClearsPendingOnsetWithoutSendingEndOfSpeech() {
        int sessionId = manager.getSessionId();
        manager.setRecordingForTest(true);
        manager.incrementInFlightSegments();
        manager.handleSpeechOnsetForTest(sessionId);

        assertTrue(manager.hasPendingSpeechOnset());
        assertFalse(manager.isSwiftKeySpeaking());

        // User stopped speaking before in-flight completed
        manager.handleSpeechOffsetForTest(sessionId);

        assertFalse(manager.isSpeaking());
        assertFalse(manager.hasPendingSpeechOnset());
        assertFalse(manager.isSwiftKeySpeaking());
    }
}
