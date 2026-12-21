package com.nitro.swiftkeywhisper.ui;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;


import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputEditText;
import com.nitro.swiftkeywhisper.R;
import com.nitro.swiftkeywhisper.audio.VadTuning;
import com.nitro.swiftkeywhisper.audio.WavWriter;
import com.nitro.swiftkeywhisper.config.ConfigManager;
import com.nitro.swiftkeywhisper.config.SettingProfiles;
import com.nitro.swiftkeywhisper.network.WhisperClient;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends AppCompatActivity {
    private static final int PERMISSION_REQ_CODE = 1001;

    // Module status check via modern LibXposed XposedService
    public static boolean isModuleActive() {
        return com.nitro.swiftkeywhisper.App.isModuleActive();
    }

    // Header & Status
    private TextView tvModuleStatus;

    // Model & Engine
    private TextInputEditText etApiKey;
    private AutoCompleteTextView autoCompleteModel;
    private MaterialButton btnFetchModels;
    private TextInputEditText etEndpoint;

    // Pipeline
    private TextView tvSilenceLabel;
    private Slider sliderSilence;
    private TextView tvAutoStopLabel;
    private Slider sliderAutoStop;
    private SwitchMaterial swSoundEffects;
    private TextView tvEarconVolumeLabel;
    private Slider sliderEarconVolume;
    private SwitchMaterial swNativePreview;
    private TextView tvAdvancedToggle;
    private View layoutAdvanced;
    private TextView tvVadOnsetLabel;
    private Slider sliderVadOnset;
    private TextView tvVadMinSpeechLabel;
    private Slider sliderVadMinSpeech;
    private TextView tvVadGateLabel;
    private Slider sliderVadGate;
    private MaterialButton btnResetDefaults;
    private SwitchMaterial swCopyToClipboard;
    private SwitchMaterial swAutoLanguage;
    private TextInputEditText etLanguage;

    // Context & Vocabulary
    private TextInputEditText etPrompt;

    // Live Test & Visualizer
    private ImageButton btnMicTest;
    private LinearProgressIndicator pbAudioVisualizer;
    private TextView tvTestStatus;
    private TextView tvLatencyBadge;
    private ImageButton btnCopyResult;
    private TextView tvTestResult;

    // Save Action
    private MaterialButton btnSave;

    private ConfigManager config;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ArrayAdapter<String> modelAdapter;
    private final List<String> availableModels = new ArrayList<>(Arrays.asList(
            "whisper-large-v3",
            "whisper-large-v3-turbo"
    ));

    // Test recording state
    private volatile boolean isTestRecording = false;
    private AudioRecord testAudioRecord = null;
    private volatile float testPeakDbfs = -90f;
    private volatile float testFloorDbfs = 0f;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Handle Android 15/16 status bar insets properly
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootLayout), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, 0);
            return insets;
        });

        config = ConfigManager.getInstance(this);

        initViews();
        setupModelDropdown();
        setupListeners();
        loadUiFromConfig();
        updateModuleStatusBadge();
        checkPermissions();
    }

    private void initViews() {
        tvModuleStatus = findViewById(R.id.tvModuleStatus);

        etApiKey = findViewById(R.id.etApiKey);
        autoCompleteModel = findViewById(R.id.autoCompleteModel);
        btnFetchModels = findViewById(R.id.btnFetchModels);
        etEndpoint = findViewById(R.id.etEndpoint);

        tvSilenceLabel = findViewById(R.id.tvSilenceLabel);
        sliderSilence = findViewById(R.id.sliderSilence);
        tvAutoStopLabel = findViewById(R.id.tvAutoStopLabel);
        sliderAutoStop = findViewById(R.id.sliderAutoStop);
        swSoundEffects = findViewById(R.id.swSoundEffects);
        tvEarconVolumeLabel = findViewById(R.id.tvEarconVolumeLabel);
        sliderEarconVolume = findViewById(R.id.sliderEarconVolume);
        swNativePreview = findViewById(R.id.swNativePreview);
        swCopyToClipboard = findViewById(R.id.swCopyToClipboard);
        swAutoLanguage = findViewById(R.id.swAutoLanguage);
        etLanguage = findViewById(R.id.etLanguage);

        tvAdvancedToggle = findViewById(R.id.tvAdvancedToggle);
        layoutAdvanced = findViewById(R.id.layoutAdvanced);
        tvVadOnsetLabel = findViewById(R.id.tvVadOnsetLabel);
        sliderVadOnset = findViewById(R.id.sliderVadOnset);
        tvVadMinSpeechLabel = findViewById(R.id.tvVadMinSpeechLabel);
        sliderVadMinSpeech = findViewById(R.id.sliderVadMinSpeech);
        tvVadGateLabel = findViewById(R.id.tvVadGateLabel);
        sliderVadGate = findViewById(R.id.sliderVadGate);
        btnResetDefaults = findViewById(R.id.btnResetDefaults);

        etPrompt = findViewById(R.id.etPrompt);

        btnMicTest = findViewById(R.id.btnMicTest);
        pbAudioVisualizer = findViewById(R.id.pbAudioVisualizer);
        tvTestStatus = findViewById(R.id.tvTestStatus);
        tvLatencyBadge = findViewById(R.id.tvLatencyBadge);
        btnCopyResult = findViewById(R.id.btnCopyResult);
        tvTestResult = findViewById(R.id.tvTestResult);

        btnSave = findViewById(R.id.btnSave);
    }

    private void setupModelDropdown() {
        modelAdapter = new ArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, availableModels);
        autoCompleteModel.setAdapter(modelAdapter);
    }

    private void setupListeners() {
        // Module Status click
        tvModuleStatus.setOnClickListener(v -> showModuleStatusDialog());


        // Fetch Live Models from Groq
        btnFetchModels.setOnClickListener(v -> fetchLiveModels());

        // Silence Slider
        sliderSilence.addOnChangeListener((slider, value, fromUser) -> {
            int ms = (int) value;
            String profile = SettingProfiles.silenceProfile(ms);
            tvSilenceLabel.setText("Silence Threshold: " + ms + " ms " + profile);
            updateAutoStopLabel();
        });

        // Auto Stop Slider
        sliderAutoStop.addOnChangeListener((slider, value, fromUser) -> updateAutoStopLabel());

        // Earcon Sound Notifications & Volume
        swSoundEffects.setOnCheckedChangeListener((buttonView, isChecked) -> {
            sliderEarconVolume.setEnabled(isChecked);
            tvEarconVolumeLabel.setAlpha(isChecked ? 1.0f : 0.5f);
        });

        sliderEarconVolume.addOnChangeListener((slider, value, fromUser) -> {
            int vol = (int) value;
            tvEarconVolumeLabel.setText("Sound Volume: " + vol + "%");
        });

        sliderEarconVolume.addOnSliderTouchListener(new com.google.android.material.slider.Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(@NonNull com.google.android.material.slider.Slider slider) {}

            @Override
            public void onStopTrackingTouch(@NonNull com.google.android.material.slider.Slider slider) {
                if (swSoundEffects.isChecked()) {
                    config.setEarconVolume((int) slider.getValue());
                    com.nitro.swiftkeywhisper.audio.EarconPlayer.getInstance(MainActivity.this).playSuccess();
                }
            }
        });

        // Enable vertical scrolling inside multiline prompt within NestedScrollView
        etPrompt.setOnTouchListener((v, event) -> {
            if (v.getId() == R.id.etPrompt) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                if ((event.getAction() & android.view.MotionEvent.ACTION_MASK) == android.view.MotionEvent.ACTION_UP) {
                    v.getParent().requestDisallowInterceptTouchEvent(false);
                }
            }
            return false;
        });

        // Advanced: speech detection tuning + reset
        tvAdvancedToggle.setOnClickListener(v -> {
            boolean show = layoutAdvanced.getVisibility() != View.VISIBLE;
            layoutAdvanced.setVisibility(show ? View.VISIBLE : View.GONE);
            tvAdvancedToggle.setText((show ? "▾" : "▸") + " ADVANCED // SPEECH DETECTION");
        });
        sliderVadOnset.addOnChangeListener((slider, value, fromUser) -> updateVadLabels());
        sliderVadMinSpeech.addOnChangeListener((slider, value, fromUser) -> updateVadLabels());
        sliderVadGate.addOnChangeListener((slider, value, fromUser) -> updateVadLabels());
        btnResetDefaults.setOnClickListener(v -> confirmResetDefaults());

        // Interactive Mic Test Button
        btnMicTest.setOnClickListener(v -> toggleTestRecording());

        // Copy Result Button
        btnCopyResult.setOnClickListener(v -> copyResultToClipboard());

        // Save Button
        btnSave.setOnClickListener(v -> saveConfig());
    }

    private void updateModuleStatusBadge() {
        if (isModuleActive()) {
            tvModuleStatus.setText("⚡ LSPosed: ACTIVE");
            tvModuleStatus.setBackgroundResource(R.drawable.bg_badge_active);
            tvModuleStatus.setTextColor(ContextCompat.getColor(this, R.color.cyber_green));
        } else {
            tvModuleStatus.setText("⚠️ LSPosed: NOT ACTIVE");
            tvModuleStatus.setBackgroundResource(R.drawable.bg_badge_inactive);
            tvModuleStatus.setTextColor(ContextCompat.getColor(this, R.color.cyber_amber));
        }
    }

    private void showModuleStatusDialog() {
        String message = isModuleActive()
                ? "LSPosed module is active!\n\nThe microphone button in Microsoft SwiftKey is routed directly to the Groq Whisper engine."
                : "LSPosed module is not enabled or SwiftKey is not in scope.\n\nPlease open LSPosed Manager, enable 'SwiftKey Whisper', and check 'Microsoft SwiftKey' in the scope list.";

        new AlertDialog.Builder(this)
                .setTitle("LSPosed Module Status")
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    private void fetchLiveModels() {
        String key = etApiKey.getText() != null ? etApiKey.getText().toString().trim() : "";
        if (key.isEmpty()) {
            Toast.makeText(this, "Please enter a valid Groq API Key first.", Toast.LENGTH_SHORT).show();
            return;
        }

        btnFetchModels.setEnabled(false);
        btnFetchModels.setText("Loading...");

        WhisperClient.fetchAvailableModels(key, new WhisperClient.ModelsCallback() {
            @Override
            public void onSuccess(List<String> models) {
                mainHandler.post(() -> {
                    btnFetchModels.setEnabled(true);
                    btnFetchModels.setText("Models");

                    availableModels.clear();
                    availableModels.addAll(models);
                    modelAdapter.notifyDataSetChanged();

                    if (!models.isEmpty()) {
                        autoCompleteModel.setText(models.get(0), false);
                    }
                    Toast.makeText(MainActivity.this, models.size() + " Whisper models loaded successfully!", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onError(String errorMessage) {
                mainHandler.post(() -> {
                    btnFetchModels.setEnabled(true);
                    btnFetchModels.setText("Models");
                    Toast.makeText(MainActivity.this, "Error: " + errorMessage, Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void loadUiFromConfig() {
        config.load(this);
        applyConfigToUi();
    }

    private void applyConfigToUi() {
        etApiKey.setText(config.getApiKey());
        autoCompleteModel.setText(config.getModel(), false);
        etEndpoint.setText(config.getEndpoint());
        etLanguage.setText(config.getLanguage());
        etPrompt.setText(config.getPrompt());

        int silenceMs = config.getSilenceTimeoutMs();
        sliderSilence.setValue(Math.max(300, Math.min(3000, silenceMs)));
        String profile = SettingProfiles.silenceProfile(silenceMs);
        tvSilenceLabel.setText("Silence Threshold: " + silenceMs + " ms " + profile);

        int autoStopMs = config.getAutoStopTimeoutMs();
        sliderAutoStop.setValue(Math.max(0, Math.min(5000, autoStopMs)));
        updateAutoStopLabel();

        swNativePreview.setChecked(config.isNativePreviewEnabled());
        swCopyToClipboard.setChecked(config.isCopyToClipboard());
        swAutoLanguage.setChecked(config.isAutoLanguage());
        swSoundEffects.setChecked(config.isSoundEffectsEnabled());
        int earconVol = config.getEarconVolume();
        sliderEarconVolume.setValue(Math.max(0, Math.min(100, earconVol)));
        sliderEarconVolume.setEnabled(config.isSoundEffectsEnabled());
        tvEarconVolumeLabel.setText("Sound Volume: " + earconVol + "%");
        tvEarconVolumeLabel.setAlpha(config.isSoundEffectsEnabled() ? 1.0f : 0.5f);

        VadTuning vad = config.vadTuning();
        sliderVadOnset.setValue(snap(Math.round(vad.onsetThreshold * 100f), 50, 95, 5));
        sliderVadMinSpeech.setValue(snap(vad.minSpeechMs, VadTuning.MIN_SPEECH_MS_FLOOR, VadTuning.MIN_SPEECH_MS_CEIL, 32));
        sliderVadGate.setValue(snap(vad.noiseGateDbfs, VadTuning.GATE_OFF_DBFS, VadTuning.GATE_MAX_DBFS, 5));
        updateVadLabels();
    }

    /** Slider values must sit exactly on a step or Material Slider throws. */
    private static float snap(int value, int from, int to, int step) {
        int clamped = Math.max(from, Math.min(to, value));
        return from + Math.round((clamped - from) / (float) step) * step;
    }

    private void updateVadLabels() {
        float onset = sliderVadOnset.getValue() / 100f;
        tvVadOnsetLabel.setText(String.format(java.util.Locale.US, "Speech Threshold: %.2f %s",
                onset, VadTuning.onsetProfile(onset)));
        int minSpeech = (int) sliderVadMinSpeech.getValue();
        tvVadMinSpeechLabel.setText("Minimum Speech: " + minSpeech + " ms"
                + (minSpeech == VadTuning.DEFAULT_MIN_SPEECH_MS ? " (Recommended)" : ""));
        int gate = (int) sliderVadGate.getValue();
        tvVadGateLabel.setText(gate <= VadTuning.GATE_OFF_DBFS
                ? "Noise Gate: Off (Recommended)" : "Noise Gate: " + gate + " dBFS");
    }

    private void confirmResetDefaults() {
        String kept = config.hasCustomEndpoint()
                ? "Your API key and custom endpoint (with its model) are kept."
                : "Your API key is kept.";
        new AlertDialog.Builder(this)
                .setTitle("Reset all settings?")
                .setMessage("Every setting returns to its default. " + kept)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset", (d, w) -> {
                    config.setApiKey(etApiKey.getText() != null ? etApiKey.getText().toString().trim() : config.getApiKey());
                    config.setEndpoint(etEndpoint.getText() != null ? etEndpoint.getText().toString().trim() : config.getEndpoint());
                    config.setModel(autoCompleteModel.getText() != null ? autoCompleteModel.getText().toString().trim() : config.getModel());
                    config.resetToDefaults();
                    config.save(this);
                    applyConfigToUi();
                    Toast.makeText(this, "Settings reset to defaults", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void saveConfig() {
        config.setApiKey(etApiKey.getText() != null ? etApiKey.getText().toString().trim() : "");
        config.setModel(autoCompleteModel.getText() != null ? autoCompleteModel.getText().toString().trim() : ConfigManager.DEFAULT_MODEL);
        config.setEndpoint(etEndpoint.getText() != null ? etEndpoint.getText().toString().trim() : ConfigManager.DEFAULT_ENDPOINT);
        config.setLanguage(etLanguage.getText() != null ? etLanguage.getText().toString().trim() : ConfigManager.DEFAULT_LANGUAGE);
        config.setPrompt(etPrompt.getText() != null ? etPrompt.getText().toString().trim() : "");
        config.setSilenceTimeoutMs((int) sliderSilence.getValue());
        config.setAutoStopTimeoutMs((int) sliderAutoStop.getValue());
        config.setNativePreviewEnabled(swNativePreview.isChecked());
        config.setCopyToClipboard(swCopyToClipboard.isChecked());
        config.setAutoLanguage(swAutoLanguage.isChecked());
        config.setSoundEffectsEnabled(swSoundEffects.isChecked());
        config.setEarconVolume((int) sliderEarconVolume.getValue());
        config.setVadOnsetThreshold(sliderVadOnset.getValue() / 100f);
        config.setVadMinSpeechMs((int) sliderVadMinSpeech.getValue());
        config.setVadNoiseGateDbfs((int) sliderVadGate.getValue());

        config.save(this);
        Toast.makeText(this, "All settings saved and applied!", Toast.LENGTH_SHORT).show();
    }

    private void toggleTestRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            checkPermissions();
            return;
        }

        if (isTestRecording) {
            // Stop recording early
            isTestRecording = false;
            btnMicTest.setBackgroundResource(R.drawable.bg_mic_idle);
            btnMicTest.setImageResource(R.drawable.ic_mic);
            tvTestStatus.setText("Status: Analyzing...");
        } else {
            startTestRecording();
        }
    }

    private void startTestRecording() {
        saveConfig();

        String apiKey = config.getApiKey();
        if (apiKey == null || apiKey.trim().isEmpty()) {
            tvTestResult.setText("> ERROR: Please enter a valid Groq API Key first.");
            return;
        }

        isTestRecording = true;
        btnMicTest.setBackgroundResource(R.drawable.bg_mic_recording);
        btnMicTest.setImageResource(R.drawable.ic_stop);
        tvTestStatus.setText("Listening... (Speak now, tap again to finish)");
        tvLatencyBadge.setVisibility(View.GONE);
        tvTestResult.setText("> Listening to audio stream...");
        testPeakDbfs = -90f;
        testFloorDbfs = 0f;
        pbAudioVisualizer.setProgress(0);

        new Thread(() -> {
            int sampleRate = 16000;
            int minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(minBuf, 4096);

            try {
                testAudioRecord = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSize
                );

                if (testAudioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IllegalStateException("AudioRecord başlatılamadı.");
                }

                testAudioRecord.startRecording();
                ByteArrayOutputStream pcmStream = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                long startTime = System.currentTimeMillis();

                // Record while flag is true, maximum 6 seconds
                while (isTestRecording && (System.currentTimeMillis() - startTime < 6000)) {
                    int read = testAudioRecord.read(buf, 0, buf.length);
                    if (read > 0) {
                        pcmStream.write(buf, 0, read);

                        // Calculate RMS energy for visualizer
                        long sum = 0;
                        for (int i = 0; i < read; i += 2) {
                            short sample = (short) ((buf[i] & 0xFF) | (buf[i + 1] << 8));
                            sum += (long) sample * sample;
                        }
                        double rms = Math.sqrt((double) sum / (read / 2.0));
                        int progress = (int) Math.min(100, (rms / 32768.0) * 400);
                        // dBFS readout to pick the Advanced noise gate (same measure the detector uses)
                        float db = VadTuning.frameDbfs(buf, 0, read);
                        if (db > testPeakDbfs) testPeakDbfs = db;
                        if (db < testFloorDbfs) testFloorDbfs = db;
                        final String level = String.format(java.util.Locale.US,
                                "Listening... now %.0f dBFS | quietest %.0f | loudest %.0f", db, testFloorDbfs, testPeakDbfs);
                        mainHandler.post(() -> {
                            pbAudioVisualizer.setProgress(progress);
                            if (isTestRecording) tvTestStatus.setText(level);
                        });
                    }
                }

                // Cleanup AudioRecord
                isTestRecording = false;
                try {
                    testAudioRecord.stop();
                    testAudioRecord.release();
                    testAudioRecord = null;
                } catch (Exception ignored) {}

                mainHandler.post(() -> {
                    btnMicTest.setBackgroundResource(R.drawable.bg_mic_idle);
                    btnMicTest.setImageResource(R.drawable.ic_mic);
                    pbAudioVisualizer.setProgress(0);
                    tvTestStatus.setText(String.format(java.util.Locale.US,
                            "Transcribing... (room %.0f dBFS, voice %.0f dBFS)", testFloorDbfs, testPeakDbfs));
                });

                byte[] pcmData = pcmStream.toByteArray();
                if (pcmData.length < 4800) {
                    mainHandler.post(() -> {
                        tvTestStatus.setText("Status: No speech detected.");
                        tvTestResult.setText("> Audio too short or microphone did not detect speech.");
                    });
                    return;
                }

                byte[] wavBytes = WavWriter.pcmToWav(pcmData, sampleRate, 1, 16);
                long reqStart = System.currentTimeMillis();

                WhisperClient.transcribe(wavBytes, config, new WhisperClient.TranscriptionCallback() {
                    @Override
                    public void onSuccess(String text) {
                        long latency = System.currentTimeMillis() - reqStart;
                        mainHandler.post(() -> {
                            tvTestStatus.setText(String.format(java.util.Locale.US,
                                    "Completed (room %.0f dBFS, voice %.0f dBFS)", testFloorDbfs, testPeakDbfs));
                            tvLatencyBadge.setText("⚡ " + latency + " ms");
                            tvLatencyBadge.setVisibility(View.VISIBLE);
                            tvTestResult.setText("> " + (text.isEmpty() ? "(Empty output)" : text));
                        });
                    }

                    @Override
                    public void onError(String errorMessage) {
                        mainHandler.post(() -> {
                            tvTestStatus.setText("Status: Error");
                            tvLatencyBadge.setVisibility(View.GONE);
                            tvTestResult.setText("> ERROR:\n" + errorMessage);
                        });
                    }
                });

            } catch (Throwable t) {
                isTestRecording = false;
                if (testAudioRecord != null) {
                    try { testAudioRecord.release(); } catch (Exception ignored) {}
                    testAudioRecord = null;
                }
                mainHandler.post(() -> {
                    btnMicTest.setBackgroundResource(R.drawable.bg_mic_idle);
                    btnMicTest.setImageResource(R.drawable.ic_mic);
                    pbAudioVisualizer.setProgress(0);
                    tvTestStatus.setText("Status: Error occurred");
                    tvTestResult.setText("> Microphone Error: " + t.getMessage());
                });
            }
        }).start();
    }

    private void copyResultToClipboard() {
        CharSequence text = tvTestResult.getText();
        if (text != null && text.length() > 2) {
            String clean = text.toString().replaceFirst("^>\\s*", "").trim();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Whisper Transcription", clean));
                Toast.makeText(this, "Text copied to clipboard!", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void checkPermissions() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    PERMISSION_REQ_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQ_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Microphone permission granted.", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Microphone permission is required for audio test.", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isTestRecording) {
            isTestRecording = false;
            if (testAudioRecord != null) {
                try { testAudioRecord.release(); } catch (Exception ignored) {}
                testAudioRecord = null;
            }
        }
    }

    /** Auto-stop runs after the VAD already waited `silence` ms, so the real total is the sum. */
    private void updateAutoStopLabel() {
        int ms = (int) sliderAutoStop.getValue();
        if (ms == 0) {
            tvAutoStopLabel.setText("Auto Stop Threshold: Disabled (Never Stop)");
            return;
        }
        int total = (int) sliderSilence.getValue() + ms;
        tvAutoStopLabel.setText("Auto Stop Threshold: " + ms + " ms " + SettingProfiles.autoStopProfile(ms)
                + "\nSession ends ~" + total + " ms after your last word (silence + auto stop)");
    }
}
