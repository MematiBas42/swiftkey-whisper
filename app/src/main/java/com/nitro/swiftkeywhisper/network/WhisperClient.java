package com.nitro.swiftkeywhisper.network;

import android.util.Log;

import com.nitro.swiftkeywhisper.config.ConfigManager;

import org.json.JSONObject;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.ConnectionPool;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class WhisperClient {
    private static final String TAG = "SwiftKeyWhisperClient";
    public static final String TAG_PARTIAL = "TAG_PARTIAL";
    public static final String TAG_SEGMENT = "TAG_SEGMENT";

    public interface ModelsCallback {
        void onSuccess(List<String> models);
        void onError(String errorMessage);
    }

    public interface TranscriptionCallback {
        void onSuccess(String text);
        void onError(String errorMessage);
    }

    // Field data (device logcat, n=11 segment calls, 98-190 KB WAV): warm request 0.34-0.59 s
    // (median ~0.45 s), cold connection (idle > pool keep-alive) up to ~2.3 s end to end.
    // A call still silent after ~4 s is stuck, so fail fast and let the retry run inside the
    // 8 s drain watchdog: 4000 (stalled attempt) + 400 (backoff) + ~2500 (cold retry) < 8000.
    // These are per-operation inactivity limits, not whole-call limits.
    public static final int CONNECT_TIMEOUT_MS = 3000;
    public static final int WRITE_TIMEOUT_MS = 4000;
    public static final int READ_TIMEOUT_MS = 4000;

    private static final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectionPool(new ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build();

    public static void cancelPartialRequests() {
        for (Call call : httpClient.dispatcher().queuedCalls()) {
            if (TAG_PARTIAL.equals(call.request().tag())) {
                call.cancel();
            }
        }
        for (Call call : httpClient.dispatcher().runningCalls()) {
            if (TAG_PARTIAL.equals(call.request().tag())) {
                call.cancel();
            }
        }
    }

    public static void cancelSegmentRequests() {
        for (Call call : httpClient.dispatcher().queuedCalls()) {
            if (TAG_SEGMENT.equals(call.request().tag())) {
                call.cancel();
            }
        }
        for (Call call : httpClient.dispatcher().runningCalls()) {
            if (TAG_SEGMENT.equals(call.request().tag())) {
                call.cancel();
            }
        }
    }

    public static void cancelAllRequests() {
        for (Call call : httpClient.dispatcher().queuedCalls()) {
            call.cancel();
        }
        for (Call call : httpClient.dispatcher().runningCalls()) {
            call.cancel();
        }
    }

    public static void transcribe(byte[] wavBytes, ConfigManager config, TranscriptionCallback callback) {
        transcribeInternal(wavBytes, config, null, TAG_SEGMENT, callback);
    }

    public static void transcribeSegment(byte[] wavBytes, ConfigManager config, String dynamicLang, TranscriptionCallback callback) {
        transcribeInternal(wavBytes, config, dynamicLang, TAG_SEGMENT, callback);
    }

    public static void transcribePartial(byte[] wavBytes, ConfigManager config, String dynamicLang, TranscriptionCallback callback) {
        transcribeInternal(wavBytes, config, dynamicLang, TAG_PARTIAL, callback);
    }

    /** Groq answers HTTP 400 code "invalid_prompt" when the prompt is too long/invalid. */
    static boolean isInvalidPromptError(int httpCode, String body) {
        return httpCode == 400 && body != null && body.contains("invalid_prompt");
    }

    private static void transcribeInternal(byte[] wavBytes, ConfigManager config, String dynamicLang, String requestTag, TranscriptionCallback callback) {
        boolean verbose = config != null && HallucinationFilter.supportsVerboseJson(config.getModel());
        transcribeInternal(wavBytes, config, dynamicLang, requestTag, callback, true, verbose);
    }

    /** HTTP 400 for a verbose_json request: the server does not know the format, resend as json. */
    static boolean isVerboseFormatRejected(int httpCode, boolean verbose) {
        return verbose && httpCode == 400;
    }

    private static void transcribeInternal(byte[] wavBytes, ConfigManager config, String dynamicLang, String requestTag, TranscriptionCallback callback, boolean withPrompt, boolean verbose) {
        String apiKey = ConfigManager.sanitizeApiKey(config != null ? config.getApiKey() : null);
        if (apiKey.isEmpty()) {
            callback.onError("API Key is not configured in SwiftKey Whisper app.");
            return;
        }

        MediaType mediaType = MediaType.parse("audio/wav");
        RequestBody fileBody = RequestBody.create(wavBytes, mediaType);

        MultipartBody.Builder bodyBuilder = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", "audio.wav", fileBody)
                .addFormDataPart("model", config.getModel())
                .addFormDataPart("response_format", verbose ? "verbose_json" : "json")
                .addFormDataPart("temperature", "0");

        // Resolve language: dynamic intent language takes precedence if autoLanguage is enabled
        String language = null;
        if (config.isAutoLanguage() && dynamicLang != null && !dynamicLang.trim().isEmpty()) {
            language = extractIsoLanguage(dynamicLang);
        }
        if (language == null || language.isEmpty()) {
            language = config.getLanguage();
        }
        if (language != null && !language.trim().isEmpty()) {
            bodyBuilder.addFormDataPart("language", language.trim().toLowerCase());
        }

        // Chained prompt with technical vocabulary and context
        String prompt = withPrompt ? config.getChainedPrompt() : null;
        if (withPrompt && language != null && !language.toLowerCase().startsWith("tr") && prompt != null && prompt.contains("Türkçe ses kaydıdır")) {
            prompt = ConfigManager.getDefaultPromptForLanguage(language);
        }
        if (prompt != null && !prompt.trim().isEmpty()) {
            bodyBuilder.addFormDataPart("prompt", prompt.trim());
        }

        Request request = new Request.Builder()
                .url(config.getEndpoint())
                .tag(requestTag)
                .addHeader("Authorization", "Bearer " + apiKey.trim())
                .post(bodyBuilder.build())
                .build();

        Call call = httpClient.newCall(request);
        if (TAG_PARTIAL.equals(requestTag)) {
            call.timeout().timeout(3500, TimeUnit.MILLISECONDS);
        }

        long startTime = System.currentTimeMillis();
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (call.isCanceled()) {
                    Log.d(TAG, "Call cancelled, ignoring failure for " + requestTag);
                    return;
                }
                Log.e(TAG, "Transcription network failure (" + requestTag + ")", e);
                callback.onError("Network error: " + e.getMessage());
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                if (call.isCanceled()) {
                    Log.d(TAG, "Call cancelled, ignoring response for " + requestTag);
                    response.close();
                    return;
                }

                long duration = System.currentTimeMillis() - startTime;
                String responseBody = response.body() != null ? response.body().string() : "";

                if (call.isCanceled()) {
                    Log.d(TAG, "Call cancelled after body read, ignoring response for " + requestTag);
                    return;
                }

                if (!response.isSuccessful()) {
                    Log.e(TAG, "API error HTTP " + response.code() + ": " + responseBody);
                    if (call.isCanceled()) {
                        Log.d(TAG, "Call cancelled, ignoring error response for " + requestTag);
                        return;
                    }
                    if (withPrompt && isInvalidPromptError(response.code(), responseBody)) {
                        // Never lose speech over an optional context prompt: resend the same audio without it.
                        Log.w(TAG, "Prompt rejected by API, retrying the same audio without prompt (" + requestTag + ")");
                        transcribeInternal(wavBytes, config, dynamicLang, requestTag, callback, false, verbose);
                        return;
                    }
                    if (isVerboseFormatRejected(response.code(), verbose)) {
                        // Per-segment metrics are optional: never lose speech over the response format.
                        Log.w(TAG, "verbose_json rejected by API, retrying the same audio as json (" + requestTag + ")");
                        transcribeInternal(wavBytes, config, dynamicLang, requestTag, callback, withPrompt, false);
                        return;
                    }
                    String errorMsg = parseErrorMessage(responseBody, response.code());
                    callback.onError(errorMsg);
                    return;
                }

                try {
                    JSONObject json = new JSONObject(responseBody);
                    String raw = json.optString("text", "").trim();
                    String text = HallucinationFilter.fromResponse(json);
                    if (!text.equals(raw)) {
                        Log.i(TAG, "Hallucination filter (" + requestTag + "): \"" + raw + "\" -> \"" + text + "\"");
                    }

                    if (call.isCanceled()) {
                        Log.d(TAG, "Call cancelled after parsing, ignoring result for " + requestTag);
                        return;
                    }

                    Log.i(TAG, "Transcription (" + requestTag + ") success in " + duration + "ms: " + text);
                    callback.onSuccess(text);
                } catch (Exception e) {
                    if (call.isCanceled()) {
                        Log.d(TAG, "Call cancelled, ignoring parse exception for " + requestTag);
                        return;
                    }
                    Log.e(TAG, "JSON parse error: " + responseBody, e);
                    callback.onError("Failed parsing response: " + e.getMessage());
                }
            }
        });
    }

    private static String extractIsoLanguage(String tag) {
        if (tag == null) return null;
        String clean = tag.trim().replace('_', '-');
        if (clean.contains("-")) {
            return clean.split("-")[0].toLowerCase();
        }
        return clean.toLowerCase();
    }

    private static String parseErrorMessage(String responseBody, int code) {
        try {
            JSONObject json = new JSONObject(responseBody);
            if (json.has("error")) {
                JSONObject errorObj = json.optJSONObject("error");
                if (errorObj != null && errorObj.has("message")) {
                    return errorObj.getString("message");
                }
                return json.getString("error");
            }
        } catch (Exception ignored) {
        }
        return "HTTP " + code + " error";
    }

    /** Text-only hallucination rules (see {@link HallucinationFilter}). */
    public static String cleanHallucinations(String text) {
        return HallucinationFilter.cleanText(text);
    }
    public static void fetchAvailableModels(String apiKey, ModelsCallback callback) {
        String cleanKey = ConfigManager.sanitizeApiKey(apiKey);
        if (cleanKey.isEmpty()) {
            callback.onError("API Key is not configured.");
            return;
        }

        Request request = new Request.Builder()
                .url("https://api.groq.com/openai/v1/models")
                .addHeader("Authorization", "Bearer " + cleanKey)
                .addHeader("User-Agent", "Mozilla/5.0")
                .get()
                .build();

        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                callback.onError("Bağlantı hatası: " + e.getMessage());
            }

            @Override
            public void onResponse(Call call, Response response) throws IOException {
                String responseBody = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    callback.onError(parseErrorMessage(responseBody, response.code()));
                    return;
                }

                try {
                    JSONObject json = new JSONObject(responseBody);
                    JSONArray data = json.getJSONArray("data");
                    List<String> models = new ArrayList<>();
                    for (int i = 0; i < data.length(); i++) {
                        JSONObject item = data.getJSONObject(i);
                        String id = item.optString("id", "");
                        if (id.toLowerCase().contains("whisper")) {
                            models.add(id);
                        }
                    }

                    Collections.sort(models, (m1, m2) -> {
                        if (m1.equals(ConfigManager.DEFAULT_MODEL)) return -1;
                        if (m2.equals(ConfigManager.DEFAULT_MODEL)) return 1;
                        return m1.compareTo(m2);
                    });

                    callback.onSuccess(models);
                } catch (Exception e) {
                    callback.onError("Ayrıştırma hatası: " + e.getMessage());
                }
            }
        });
    }

}
