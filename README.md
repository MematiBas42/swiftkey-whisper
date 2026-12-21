<div align="center">

# 🎙️ SwiftKeyWhisper

**Next-Generation Whisper-Powered Voice Typing for Microsoft SwiftKey**

[![GitHub Release](https://img.shields.io/github/v/release/MematiBas42/swiftkey-whisper?style=for-the-badge&logo=github&color=blue)](https://github.com/MematiBas42/swiftkey-whisper/releases/latest)
[![Build Status](https://img.shields.io/github/actions/workflow/status/MematiBas42/swiftkey-whisper/release.yml?style=for-the-badge&logo=githubactions&logoColor=white)](https://github.com/MematiBas42/swiftkey-whisper/actions)
[![Downloads](https://img.shields.io/github/downloads/MematiBas42/swiftkey-whisper/total?style=for-the-badge&logo=github&color=purple)](https://github.com/MematiBas42/swiftkey-whisper/releases)
[![Android API](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com/)
[![License](https://img.shields.io/github/license/MematiBas42/swiftkey-whisper?style=for-the-badge&color=orange)](LICENSE)
[![Framework](https://img.shields.io/badge/Framework-LSPosed%20%2F%20Xposed-9C27B0?style=for-the-badge)](https://github.com/LSPosed/LSPosed)

<br/>

*Replace traditional cloud/device voice input with ultra-fast Groq Whisper AI while retaining 100% of SwiftKey's native fluency, grammar prediction, haptics, and Lottie animations.*

[Features](#-key-features) • [Screenshots](#-screenshots) • [Architecture](#-architecture--data-flow) • [Quick Start](#-quick-start) • [Configuration](#-configuration) • [Security](#-security--privacy)

---

</div>

## 🌟 Overview

**SwiftKeyWhisper** is a lightweight LSPosed module that seamlessly redirects Microsoft SwiftKey's internal `SpeechRecognizer` pipeline to the state-of-the-art **OpenAI Whisper Large v3** model hosted on **Groq Cloud**.

Instead of treating voice input as a separate detached keyboard overlay, SwiftKeyWhisper hooks directly into the core IME pipeline. It allows users to dictate seamlessly at human conversational speed with live words from the phone's own recognizer while you speak, zero transcription stutter, and perfect Turkish/English mixed technical phrase comprehension.

---

## 📱 Screenshots

<div align="center">
  <img src="docs/screenshots/settings_main.jpg" width="260" alt="Model, endpoint and recognition pipeline" />
  &nbsp;
  <img src="docs/screenshots/settings_advanced.jpg" width="260" alt="Live preview, clipboard and advanced speech detection" />
  &nbsp;
  <img src="docs/screenshots/settings_reset_test.jpg" width="260" alt="Diagnostics, reset and live audio test" />
  <p><em>Companion app: model and pipeline timing · live preview, clipboard and Advanced speech detection · diagnostics, reset and the live mic test.</em></p>
</div>

---

## ⚡ Key Features

<table>
<tr>
<td width="50%">

### 🚀 Live Preview + Whisper Final
* **Groq LPU Hardware Acceleration:** Leveraging Whisper Large v3 inference with sub-350ms turnaround times.
* **Live Preview:** The same mic audio is piped to the phone's speech service, so words appear in SwiftKey's composing region as you speak at no API cost; Whisper then replaces each sentence.

</td>
<td width="50%">

### 🧠 Native Fluency Engine Integration
* **Preserved Predictions & Learning:** Dictated text is processed through SwiftKey's native language models, retaining automatic capitalization, dynamic spacing, punctuation corrections, and personal dictionary learning.

</td>
</tr>
<tr>
<td width="50%">

### 🎙️ Hardware Dual-Mic Beamforming
* **`AudioSource.VOICE_RECOGNITION`:** Harnesses device multi-microphone arrays (e.g., Qualcomm Fluence DSP) to isolate the speaker's voice and hardware-attenuate ambient sound.
* **AudioFX Integration:** Proactively attaches `NoiseSuppressor` and `AutomaticGainControl` to balance far-field whisper and loud speech.

</td>
<td width="50%">

### 🧠 On-Device Silero VAD (Deep Neural Network)
* **Deep Neural Network Voice Activity Detection:** Powered by Microsoft ONNX Runtime Mobile and Silero VAD, which scores every 32 ms frame with the probability that it is human speech.
* **Tunable (Advanced):** Human voice probability, minimum speech length and a loudness noise gate. Word beginnings are always kept: audio from at least 300 ms before the detected start is prepended.
* **Pre-Warmed 0ms Singleton:** Model is pre-warmed in memory upon IME launch, eliminating cold-start delay for instant mic response.

</td>
</tr>
<tr>
<td width="50%">

### 🎨 Synchronized Lottie State Machine
* **Frame-Accurate Mic Visuals:** Synchronizes SwiftKey's `LottieVoiceMicrophoneView` states (`VOICE_OFF`, `VOICE_QUIET`, `VOICE_TALK`) with real-time speech activity and cancellation events.
* **Tap to Finish:** Tapping the mic while recording ends the session like the silence auto-stop, so pending speech is still written. Delete, back or closing the keyboard still cancel.

</td>
<td width="50%">

### 🔔 Native Dictation Earcons & Volume Control
* **Authentic Audio Cues:** Includes original start/stop acoustic earcons powered by `SoundPool` with customizable volume (0-100%).
* **Ringer-Aware:** Strictly respects Android system silent and vibration profiles (`USAGE_ASSISTANCE_SONIFICATION`).

</td>
</tr>
</table>

---

## 🏗️ Architecture & Data Flow

SwiftKeyWhisper intercepts voice recognition at the application boundary and processes audio through a multi-stage streaming pipeline:

```mermaid
flowchart TD
    subgraph UI ["SwiftKey IME Interface"]
        MicBtn["Mic Button Click / Gesture"]
        Lottie["Lottie Voice Mic View<br/>(State: Quiet / Talk / Off)"]
        Fluency["SwiftKey Fluency Engine<br/>(Auto-Caps, Smart Spacing)"]
    end

    subgraph Hook ["LSPosed Interception Layer"]
        SRH["SpeechRecognizerHook"]
        Epoch["Session Epoch Guard<br/>(Prevents Zombie Sessions)"]
    end

    subgraph AudioEngine ["Native Audio Engine"]
        AR["AudioRecord (16kHz Mono)<br/>AudioSource.VOICE_RECOGNITION"]
        DSP["Hardware Beamforming & AudioFX<br/>(NoiseSuppressor + AGC)"]
        VAD["VoiceActivityDetector<br/>(Silero VAD DNN - ONNX Runtime)"]
        Earcon["EarconPlayer (SoundPool)"]
    end

    subgraph Cloud ["Groq AI Engine"]
        WhisperFinal["Final Whisper Large v3<br/>(Segment Context Chaining)"]
    end

    MicBtn --> SRH
    SRH --> Epoch
    Epoch --> AR
    AR --> DSP
    DSP --> VAD
    VAD -->|Speech Onset / Offset| Lottie
    VAD -->|Speech Start / End| Earcon
    AR -->|PCM pipe| Preview["Device Recognizer<br/>(Live Preview)"]
    VAD -->|Committed Sentence| WhisperFinal
    Preview -->|setComposingText| Fluency
    WhisperFinal -->|onResults| Fluency
```

---

## 📲 Quick Start

### Requirements
* Android 7.0 – 16 (Tested and verified on Android 16)
* Root access via Magisk, KernelSU, or APatch
* [LSPosed Framework](https://github.com/LSPosed/LSPosed) installed and active
* [Microsoft SwiftKey Keyboard](https://play.google.com/store/apps/details?id=com.touchtype.swiftkey) (Tested on `v9.13.18.4`)
* A free [Groq Cloud API Key](https://console.groq.com/keys)

### Installation

1. **Download the APK:**
   * Grab the latest signed APK from the [Releases](https://github.com/MematiBas42/swiftkey-whisper/releases/latest) page: `SwiftKeyWhisper-vX.Y.Z-arm64-v8a.apk` for almost every modern phone (`armeabi-v7a` for old 32-bit devices, `x86_64` for emulators).
2. **Enable in LSPosed:**
   * Open the LSPosed Manager.
   * Locate **SwiftKeyWhisper** under the Modules tab.
   * Enable the module and ensure **Microsoft SwiftKey** (`com.touchtype.swiftkey`) is selected in the scope.
3. **Configure API Key:**
   * Open the **SwiftKeyWhisper** companion app from your launcher.
   * Enter your **Groq API Key**.
   * Customize language, silence timeout, and audio cues to your preference.
   * Tap **Save Configuration**.
4. **Enjoy Seamless Dictation:**
   * Open any app, bring up SwiftKey, and tap the microphone icon.

---

## ⚙️ Configuration

All options are set in the companion app and stored as module preferences (keys below):

| Option | Key | Default | Description |
| :--- | :--- | :---: | :--- |
| **API Key** | `api_key` | *None* | Your Groq Cloud API Key (`gsk_...`). |
| **Model** | `model` | `whisper-large-v3` | Groq Whisper model endpoint. |
| **Language** | `language` | system language | Fallback language code (`en`, `tr`, etc.). Supports auto-detection. |
| **Auto Language** | `auto_language` | `true` | Matches keyboard's active input language dynamically. |
| **Prompt / Context** | `prompt` | `""` | Initial prompt for Whisper context and vocabulary steering. |
| **Silence Timeout** | `silence_timeout_ms` | `1000 ms` | Duration of silence before finalizing sentence segment via Silero VAD. |
| **Auto Stop Timeout** | `auto_stop_timeout_ms` | `3000 ms` | Duration of silence before automatically ending session to static mic (0 to disable / continuous). |
| **Live Preview** | `native_preview` | `true` | Android 13+: our mic audio is piped to the phone's speech service (`EXTRA_AUDIO_SOURCE`) for live words at no API cost; Whisper replaces each sentence with its final text and the native text is the fallback when Whisper returns nothing. |
| **Copy to Clipboard** | `copy_to_clipboard` | `true` | Each finished dictation becomes one clipboard entry (visible in SwiftKey clipboard history). Never for cancelled sessions or password/incognito fields. |
| **Sound Effects** | `sound_effects_enabled` | `true` | Plays low-latency start/stop dictation earcons. |
| **Earcon Volume** | `earcon_volume` | `50%` | Relative volume slider (0-100%) for acoustic cues, respecting ringer mode. |

**Advanced // Speech Detection** (collapsed section; defaults match the tuned built-in detector):

| Option | Key | Default | Description |
| :--- | :--- | :---: | :--- |
| **Human Voice Probability** | `vad_onset_threshold` | `0.70` | Silero's per-frame speech probability needed to start a sentence (0.50–0.95). Raise it if fans, traffic or clicks start dictation; the end-of-speech threshold follows it. |
| **Minimum Speech** | `vad_min_speech_ms` | `160 ms` | Speech must last this long to count (96–480 ms). Raise it to ignore taps, clicks and breaths. |
| **Noise Gate** | `vad_noise_gate_dbfs` | `Off` | Sound quieter than this (−70…−30 dBFS) cannot start speech. Use it for TV or people talking further away: they are human voice too, but quieter than you. The mic test shows your room and voice levels to pick a value between them. Applies to the start only, so soft word endings are kept. |
| **Diagnostic Recordings** | `diagnostic_recording` | `false` | Keeps the last 5 audio segments sent to Whisper in SwiftKey's private cache for troubleshooting. Turning it off deletes them. |
| **Reset All Settings** | — | — | Restores every default. Keeps the API key, and a custom endpoint together with its model. |

> **Cross-Process Storage:** Settings are stored in the module's preferences and shared with SwiftKey through LibXposed `RemotePreferences`; changes apply from the next dictation. Android removes them when the app is uninstalled.

---

## 🔒 Security & Privacy

* **Zero Hardcoded Secrets & Clean Uninstallation:** No API keys or private tokens are embedded in the APK binary. Keys are stored strictly within Android module `SharedPreferences` (`swiftkey_whisper_prefs.xml`), which Android automatically purges when the companion app is uninstalled.
* **Live Preview audio:** With `native_preview` on, the audio is also streamed to the device speech service (on Google-equipped phones this is Google's online recognizer). Turn it off to send audio only to your Whisper endpoint.
* **Hallucination filter:** `whisper-*` models are queried with `verbose_json`; per-segment `no_speech_prob`/`compression_ratio` plus a phrase list drop text Whisper invents on silence (e.g. "Altyazı M.K.", "Thanks for watching") without removing real speech.
* **In-Memory Audio:** Audio is kept in memory as PCM, converted to WAV and sent to your endpoint over HTTPS. Nothing is written to disk unless you turn on **Diagnostic Recordings** (last 5 segments, SwiftKey's private cache, deleted when turned off).

---

## 🤝 Contributing

Contributions, issues, and feature requests are welcome! Feel free to check the [issues page](https://github.com/MematiBas42/swiftkey-whisper/issues).

1. Fork the repository
2. Create your feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'feat: Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

---

## 📄 License

This project is licensed under the **Apache License 2.0** - see the [LICENSE](LICENSE) file for details.

<div align="center">
  <sub>Crafted with precision for enthusiasts who demand flawless voice dictation on Android.</sub>
</div>
