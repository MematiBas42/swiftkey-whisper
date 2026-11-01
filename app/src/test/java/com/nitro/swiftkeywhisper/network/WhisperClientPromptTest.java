package com.nitro.swiftkeywhisper.network;

import org.junit.Test;

import static org.junit.Assert.*;

public class WhisperClientPromptTest {
    private static final String BODY = "{\"error\":{\"message\":\"prompt length must be 896 characters or fewer, but provided prompt contains 993 characters\",\"type\":\"invalid_request_error\",\"code\":\"invalid_prompt\"}}";

    @Test
    public void invalidPromptResponseIsDetected() {
        assertTrue(WhisperClient.isInvalidPromptError(400, BODY));
    }

    @Test
    public void otherErrorsAreNotTreatedAsInvalidPrompt() {
        assertFalse(WhisperClient.isInvalidPromptError(401, "{\"error\":{\"code\":\"invalid_api_key\"}}"));
        assertFalse(WhisperClient.isInvalidPromptError(400, "{\"error\":{\"code\":\"invalid_audio\"}}"));
        assertFalse(WhisperClient.isInvalidPromptError(500, BODY));
        assertFalse(WhisperClient.isInvalidPromptError(400, null));
    }
}
