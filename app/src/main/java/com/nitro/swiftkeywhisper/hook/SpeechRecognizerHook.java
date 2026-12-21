package com.nitro.swiftkeywhisper.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.SpeechRecognizer;
import android.util.Log;

import com.nitro.swiftkeywhisper.audio.AudioRecorderManager;
import com.nitro.swiftkeywhisper.audio.NativePreviewEngine;
import com.nitro.swiftkeywhisper.audio.SessionClipboard;
import com.nitro.swiftkeywhisper.config.ConfigManager;
import com.nitro.swiftkeywhisper.util.ReflectionHelper;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public class SpeechRecognizerHook {
    private static final String TAG = "SwiftKeyWhisperHook";

    private static final Map<Object, RecognitionListener> listenerMap = new WeakHashMap<>();
    private static volatile RecognitionListener activeListener;
    private static WeakReference<Object> activeRecognizerRef = new WeakReference<>(null);
    private static Context appContext;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static final Set<Class<?>> hookedClasses = new HashSet<>();
    private static WeakReference<Object> lastLottieViewRef = new WeakReference<>(null);
    private static volatile boolean isSessionStarted = false;

    // Lottie range last applied by us: re-applying restarts the animation from its first frame,
    // and live preview partials arrive several times per second.
    private static final int RANGE_NONE = -1;
    private static final int RANGE_OPEN = 0;
    private static final int RANGE_QUIET = 1;
    private static final int RANGE_TALK = 2;
    private static volatile int lastLottieRange = RANGE_NONE;

    public static void initHook(XposedModule module, ClassLoader classLoader, Context context) {
        appContext = context;

        try {
            // 1. Hook createSpeechRecognizer factory methods to intercept any runtime instance/subclass
            try {
                Method create1 = SpeechRecognizer.class.getDeclaredMethod("createSpeechRecognizer", Context.class);
                module.hook(create1)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            if (result != null) {
                                hookSpeechRecognizerClass(module, result.getClass());
                            }
                            return result;
                        });
            } catch (Throwable t) {
                module.log(Log.WARN, TAG, "Failed hooking createSpeechRecognizer(Context): " + t.getMessage());
            }

            try {
                Method create2 = SpeechRecognizer.class.getDeclaredMethod("createSpeechRecognizer", Context.class, ComponentName.class);
                module.hook(create2)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object result = chain.proceed();
                            if (result != null) {
                                hookSpeechRecognizerClass(module, result.getClass());
                            }
                            return result;
                        });
            } catch (Throwable t) {
                module.log(Log.WARN, TAG, "Failed hooking createSpeechRecognizer(Context, ComponentName): " + t.getMessage());
            }

            // 2. Hook base SpeechRecognizer.class
            hookSpeechRecognizerClass(module, SpeechRecognizer.class);

            // 3. Hook Android 14/15/16 implementation class android.speech.SpeechRecognizerImpl
            Class<?> implClass = null;
            try {
                implClass = Class.forName("android.speech.SpeechRecognizerImpl");
            } catch (ClassNotFoundException ignored) {
                try {
                    implClass = Class.forName("android.speech.SpeechRecognizerImpl", true, classLoader);
                } catch (Throwable ignored2) {}
            }

            if (implClass != null) {
                hookSpeechRecognizerClass(module, implClass);
                module.log(Log.INFO, TAG, "android.speech.SpeechRecognizerImpl targeted for hooks");
            }

            // 4. Hook SwiftKey Lottie voice animation view to guarantee calm resting waveform
            hookLottieVoiceMicrophoneView(module, classLoader);

            // 5. Hook KeyboardService.onUpdateSelection to detect host app text clearing (e.g. WhatsApp send)
            hookKeyboardService(module, classLoader);

            module.log(Log.INFO, TAG, "SpeechRecognizer factory hooks initialized");

        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Error initializing SpeechRecognizer hooks: " + t.getMessage(), t);
        }
    }

    private static boolean isActiveRecognizer(Object thisObject) {
        if (thisObject == null) return false;
        Object active = activeRecognizerRef.get();
        if (active == null) return false;
        if (thisObject == active) return true;

        // In Android 14+, SpeechRecognizerProxy delegates to SpeechRecognizerImpl (mDelegate)
        try {
            Object delegate = ReflectionHelper.getObjectField(active, "mDelegate");
            if (delegate == thisObject) return true;
        } catch (Throwable ignored) {}

        try {
            Object delegate = ReflectionHelper.getObjectField(thisObject, "mDelegate");
            if (delegate == active) return true;
        } catch (Throwable ignored) {}

        return false;
    }

    private static synchronized void hookSpeechRecognizerClass(XposedModule module, Class<?> clazz) {
        if (clazz == null || hookedClasses.contains(clazz)) {
            return;
        }
        hookedClasses.add(clazz);
        module.log(Log.INFO, TAG, "Hooking methods on class: " + clazz.getName());

        try {
            // A. Hook setRecognitionListener
            try {
                Method setListener = clazz.getDeclaredMethod("setRecognitionListener", RecognitionListener.class);
                module.hook(setListener)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object thisObj = chain.getThisObject();
                            if (NativePreviewEngine.isOwnRecognizer(thisObj)) {
                                return chain.proceed(); // our live-preview recognizer, not SwiftKey's
                            }
                            Object listenerArg = chain.getArg(0);
                            if (thisObj != null && listenerArg instanceof RecognitionListener) {
                                listenerMap.put(thisObj, (RecognitionListener) listenerArg);
                            }
                            activeListener = (RecognitionListener) listenerArg;
                            module.log(Log.INFO, TAG, "Captured RecognitionListener on " + clazz.getSimpleName() +
                                    " (" + System.identityHashCode(thisObj) + "): " +
                                    (activeListener != null ? activeListener.getClass().getName() : "null"));
                            return chain.proceed();
                        });
            } catch (NoSuchMethodException ignored) {}

            // B. Hook startListening (intercept and suppress system speech service)
            try {
                Method startListening = clazz.getDeclaredMethod("startListening", Intent.class);
                module.hook(startListening)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object thisObj = chain.getThisObject();
                            if (NativePreviewEngine.isOwnRecognizer(thisObj)) {
                                return chain.proceed();
                            }
                            module.log(Log.INFO, TAG, ">>> Intercepted startListening() on " + clazz.getSimpleName() +
                                    " (" + System.identityHashCode(thisObj) + ")");

                            activeRecognizerRef = new WeakReference<>(thisObj);
                            isSessionStarted = false;

                            RecognitionListener listener = listenerMap.get(thisObj);
                            if (listener == null) {
                                try {
                                    Object delegate = ReflectionHelper.getObjectField(thisObj, "mDelegate");
                                    if (delegate != null) {
                                        listener = listenerMap.get(delegate);
                                    }
                                } catch (Throwable ignored) {}
                            }
                            if (listener != null) {
                                activeListener = listener;
                            }

                            Intent intent = (Intent) chain.getArg(0);
                            String dynamicLang = null;
                            if (intent != null) {
                                dynamicLang = intent.getStringExtra("android.speech.extra.LANGUAGE");
                                if (dynamicLang == null) {
                                    dynamicLang = intent.getStringExtra("android.speech.extra.LANGUAGE_PREFERENCE");
                                }
                                module.log(Log.INFO, TAG, "Intercepted Intent language: " + dynamicLang);
                            }

                            ConfigManager config = ConfigManager.getInstance(appContext);
                            try {
                                SharedPreferences remotePrefs = module.getRemotePreferences(ConfigManager.PREFS_NAME);
                                if (remotePrefs != null) {
                                    config.loadFromPreferences(remotePrefs);
                                }
                            } catch (Throwable t) {
                                module.log(Log.WARN, TAG, "Failed reloading RemotePreferences in startListening: " + t.getMessage());
                            }

                            AudioRecorderManager.getInstance().startRecording(
                                    appContext,
                                    activeListener,
                                    config,
                                    dynamicLang
                            );

                            // Do NOT call chain.proceed(); return null to suppress system SpeechRecognizer IPC
                            return null;
                        });
            } catch (NoSuchMethodException ignored) {}

            // C. Hook stopListening
            try {
                Method stopListening = clazz.getDeclaredMethod("stopListening");
                module.hook(stopListening)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object thisObj = chain.getThisObject();
                            if (NativePreviewEngine.isOwnRecognizer(thisObj)) {
                                return chain.proceed();
                            }
                            module.log(Log.INFO, TAG, ">>> Intercepted stopListening() on " + clazz.getSimpleName() +
                                    " (" + System.identityHashCode(thisObj) + ")");
                            if (isActiveRecognizer(thisObj)) {
                                AudioRecorderManager.getInstance().stopListening();
                            } else {
                                module.log(Log.INFO, TAG, "Ignoring stopListening() on inactive recognizer (" +
                                        System.identityHashCode(thisObj) + ")");
                            }
                            return null;
                        });
            } catch (NoSuchMethodException ignored) {}

            // D. Hook cancel
            try {
                Method cancel = clazz.getDeclaredMethod("cancel");
                module.hook(cancel)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object thisObj = chain.getThisObject();
                            if (NativePreviewEngine.isOwnRecognizer(thisObj)) {
                                return chain.proceed();
                            }
                            module.log(Log.INFO, TAG, "Intercepted cancel() on " + clazz.getSimpleName() +
                                    " (" + System.identityHashCode(thisObj) + ")");
                            if (isActiveRecognizer(thisObj)) {
                                activeRecognizerRef.clear();
                                activeListener = null;
                                AudioRecorderManager.getInstance().cancel();
                                resetLottieMicrophoneView(module);
                            } else {
                                module.log(Log.INFO, TAG, "Ignoring cancel() on inactive recognizer (" +
                                        System.identityHashCode(thisObj) + ")");
                            }
                            return null;
                        });
            } catch (NoSuchMethodException ignored) {}

            // E. Hook destroy
            try {
                Method destroy = clazz.getDeclaredMethod("destroy");
                module.hook(destroy)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object thisObj = chain.getThisObject();
                            if (NativePreviewEngine.isOwnRecognizer(thisObj)) {
                                return chain.proceed();
                            }
                            module.log(Log.INFO, TAG, "Intercepted destroy() on " + clazz.getSimpleName() +
                                    " (" + System.identityHashCode(thisObj) + ")");
                            if (isActiveRecognizer(thisObj)) {
                                module.log(Log.INFO, TAG, "Destroying active recognizer, stopping voice session");
                                activeRecognizerRef.clear();
                                activeListener = null;
                                AudioRecorderManager.getInstance().cancel();
                                resetLottieMicrophoneView(module);
                            } else {
                                module.log(Log.INFO, TAG, "Ignoring destroy() on inactive recognizer (" +
                                        System.identityHashCode(thisObj) + ", e.g. background check)");
                            }
                            return null;
                        });
            } catch (NoSuchMethodException ignored) {}

            module.log(Log.INFO, TAG, "Successfully hooked speech methods on " + clazz.getName());

        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Failed hooking methods on " + clazz.getName() + ": " + t.getMessage());
        }
    }

    public static void resetLottieMicrophoneView(XposedModule module) {
        isSessionStarted = false;
        lastLottieRange = RANGE_NONE;
        Object view = lastLottieViewRef != null ? lastLottieViewRef.get() : null;
        if (view != null) {
            mainHandler.post(() -> {
                try {
                    ReflectionHelper.callMethod(view, "f", 0, 0, 0);
                    if (module != null) {
                        module.log(Log.INFO, TAG, "resetLottieMicrophoneView: forced idle via native f(0,0,0)");
                    }
                } catch (Throwable ignored) {}
            });
        }
    }

    private static void hookLottieVoiceMicrophoneView(XposedModule module, ClassLoader classLoader) {
        try {
            Class<?> lottieViewClass = null;
            try {
                lottieViewClass = Class.forName("com.swiftkey.voice.LottieVoiceMicrophoneView", true, classLoader);
            } catch (Throwable t) {
                module.log(Log.WARN, TAG, "LottieVoiceMicrophoneView not found: " + t.getMessage());
                return;
            }

            // Mic tap while recording = "I'm done": finish like the silence auto-stop so the pending
            // speech is still written. SwiftKey would map the tap to Over(BUTTON) -> destroy() -> cancel.
            final Class<?> micViewClass = lottieViewClass;
            try {
                Method performClick = android.view.View.class.getDeclaredMethod("performClick");
                module.hook(performClick)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object view = chain.getThisObject();
                            if (view != null && micViewClass.isInstance(view)
                                    && AudioRecorderManager.getInstance().finishOnUserTap()) {
                                module.log(Log.INFO, TAG, "Mic tapped while recording: finishing session, tap consumed");
                                return true;
                            }
                            if (view != null && micViewClass.isInstance(view)) {
                                module.log(Log.INFO, TAG, "Mic tap passed to SwiftKey (not recording)");
                            }
                            return chain.proceed();
                        });
                module.log(Log.INFO, TAG, "Hooked View.performClick for LottieVoiceMicrophoneView");
            } catch (Throwable t) {
                module.log(Log.WARN, TAG, "Failed hooking View.performClick: " + t.getMessage());
            }

            // Capture instance from constructor
            for (Constructor<?> ctor : lottieViewClass.getDeclaredConstructors()) {
                module.hook(ctor)
                        .setPriority(XposedInterface.PRIORITY_DEFAULT)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            chain.proceed();
                            lastLottieViewRef = new WeakReference<>(chain.getThisObject());
                            module.log(Log.INFO, TAG, "Captured LottieVoiceMicrophoneView instance from constructor");
                            return null; // Constructors MUST return null in LibXposed!
                        });
            }

            for (Method method : lottieViewClass.getDeclaredMethods()) {
                if ("setState".equals(method.getName()) && method.getParameterTypes().length == 1) {
                    module.hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object b1Var = chain.getArg(0);
                                if (b1Var != null && handleLottieState(module, chain.getThisObject(), b1Var)) {
                                    return null;
                                }
                                return chain.proceed();
                            });
                    module.log(Log.INFO, TAG, "Hooked LottieVoiceMicrophoneView.setState successfully!");
                } else if ("onAnimationRepeat".equals(method.getName()) && method.getParameterTypes().length == 1) {
                    module.hook(method)
                            .setPriority(XposedInterface.PRIORITY_HIGHEST)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object view = chain.getThisObject();
                                if (AudioRecorderManager.getInstance().isRecordingActive()) {
                                    boolean speaking = AudioRecorderManager.getInstance().isSpeaking();
                                    ReflectionHelper.callMethod(view, "f", speaking ? 152 : 32, speaking ? 281 : 151, -1);
                                    lastLottieRange = speaking ? RANGE_TALK : RANGE_QUIET;
                                    return null; // Suppress SwiftKey's fallback while recording is active
                                }
                                return chain.proceed(); // Recording inactive: let SwiftKey execute native q0 -> g() cooldown!
                            });
                    module.log(Log.INFO, TAG, "Hooked LottieVoiceMicrophoneView.onAnimationRepeat successfully!");
                }
            }
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Failed to hook LottieVoiceMicrophoneView: " + t.getMessage());
        }
    }

    private static boolean handleLottieState(XposedModule module, Object view, Object b1Var) {
        lastLottieViewRef = new WeakReference<>(view);
        String className = b1Var.getClass().getName();
        String str = b1Var.toString();

        // 1. VoiceTypingStarting (v50.b1 in 9.13+)
        if (str.startsWith("VoiceTypingStarting") || className.endsWith(".b1")) {
            isSessionStarted = false;
            lastLottieRange = RANGE_NONE;
            return false; // Let SwiftKey handle starting natively
        }

        // 2. VoiceTypingStarted (v50.a1 in 9.13+, u50.z0 in older): Triggered by onReadyForSpeech
        if (str.startsWith("VoiceTypingStarted") || className.endsWith(".a1") || (className.endsWith(".z0") && !str.contains("SegmentCompleted"))) {
            boolean speaking = AudioRecorderManager.getInstance().isSpeaking();

            try {
                ReflectionHelper.setObjectField(view, "u", b1Var);
                ReflectionHelper.setObjectField(view, "f7068t", b1Var);
            } catch (Throwable ignored) {}

            // Reset SwiftKey's cooldown lock flag (f7421s in 9.13+, f7067s in older) so native g() cooldown can run on session end
            boolean flagReset = false;
            try {
                ReflectionHelper.setBooleanField(view, "f7421s", false);
                flagReset = true;
            } catch (Throwable ignored) {}
            if (!flagReset) {
                try {
                    ReflectionHelper.setBooleanField(view, "f7067s", false);
                    flagReset = true;
                } catch (Throwable ignored) {}
            }
            if (!flagReset) {
                try {
                    for (Field f : view.getClass().getDeclaredFields()) {
                        if (f.getType() == boolean.class && !Modifier.isFinal(f.getModifiers())) {
                            f.setAccessible(true);
                            f.setBoolean(view, false);
                            break;
                        }
                    }
                } catch (Throwable ignored) {}
            }

            if (!speaking) {
                // If mic is freshly opened from idle (!isSessionStarted), play opening animation 1 -> 151
                // Once session is started, transition to calm quiet wave 32 -> 151 (never rewind to frame 1 static mic!)
                if (!isSessionStarted) {
                    isSessionStarted = true;
                    ReflectionHelper.callMethod(view, "f", 1, 151, -1);
                    lastLottieRange = RANGE_OPEN;
                    module.log(Log.INFO, TAG, "LottieVoiceMicrophoneView: Fresh open f(1, 151, -1) for " + className);
                } else {
                    ReflectionHelper.callMethod(view, "f", 32, 151, -1);
                    lastLottieRange = RANGE_QUIET;
                    module.log(Log.INFO, TAG, "LottieVoiceMicrophoneView: Switched to calm quiet wave f(32, 151, -1) for " + className + " (speaking=false)");
                }
            } else {
                isSessionStarted = true;
                ReflectionHelper.callMethod(view, "f", 152, 281, -1);
                lastLottieRange = RANGE_TALK;
                module.log(Log.INFO, TAG, "LottieVoiceMicrophoneView: Started active talk wave f(152, 281, -1) for " + className + " (speaking=true)");
            }
            return true;
        }

        // 3. VoiceTypingPartialFragment / SegmentCompleted (v50.r0, v50.z0 in 9.13+, u50.p0, u50.k0 in older)
        else if (str.startsWith("VoiceTypingPartialFragment") || str.startsWith("VoiceTypingSegmentCompleted")
                || className.endsWith(".r0") || className.endsWith(".z0") || className.endsWith(".p0") || className.endsWith(".k0") || className.endsWith(".y0")) {
            boolean speaking = AudioRecorderManager.getInstance().isSpeaking();

            try {
                ReflectionHelper.setObjectField(view, "u", b1Var);
                ReflectionHelper.setObjectField(view, "f7068t", b1Var);
            } catch (Throwable ignored) {}

            int desired = speaking ? RANGE_TALK : RANGE_QUIET;
            if (desired != lastLottieRange) {
                ReflectionHelper.callMethod(view, "f", speaking ? 152 : 32, speaking ? 281 : 151, -1);
                lastLottieRange = desired;
            }
            return true;
        }

        // 4. VoiceTypingOver (v50.q0 in 9.13+, u50.o0 in older), VoiceTypingError (v50.o0 in 9.13+), VoiceTypingIdle (v50.f1, u50.e1)
        else if (str.startsWith("VoiceTypingOver") || str.startsWith("VoiceTypingError") || str.startsWith("VoiceTypingIdle")
                || className.endsWith(".q0") || className.endsWith(".o0") || className.endsWith(".e1") || className.endsWith(".f1")) {
            isSessionStarted = false;
            lastLottieRange = RANGE_NONE;

            if (AudioRecorderManager.getInstance().isRecordingActive()) {
                module.log(Log.INFO, TAG, "LottieVoiceMicrophoneView: stopping active recording on " + className);
                AudioRecorderManager.getInstance().cancel();
            }

            // DO NOT CONSUME! Allow SwiftKey's native setState(q0/f1/o0) to run (chain.proceed).
            // SwiftKey sets this.u = c1Var and handles the cooldown to static mic.
            return false;
        }
        return false;
    }

    private static void hookKeyboardService(XposedModule module, ClassLoader classLoader) {
        try {
            Class<?> keyboardServiceClass = Class.forName("com.touchtype.KeyboardService", true, classLoader);

            for (Method method : keyboardServiceClass.getDeclaredMethods()) {
                // 1. onUpdateSelection: framework notifies of selection/cursor resets
                if ("onUpdateSelection".equals(method.getName()) && method.getParameterTypes().length == 6) {
                    module.hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                int newSelStart = (int) chain.getArg(2);
                                int newSelEnd = (int) chain.getArg(3);

                                if (newSelStart == 0 && newSelEnd == 0 && AudioRecorderManager.getInstance().isRecording()) {
                                    if (AudioRecorderManager.getInstance().hasPendingUtterance()) {
                                        Log.i(TAG, "onUpdateSelection(0,0): host app cleared editor, stopping voice session.");
                                        AudioRecorderManager.getInstance().stopSessionOnEditorCleared();
                                    }
                                }
                                return chain.proceed();
                            });
                }

                // 2. onStartInput: host app resets/restarts input when sending a message
                if ("onStartInput".equals(method.getName()) && method.getParameterTypes().length == 2
                        && method.getParameterTypes()[0] == android.view.inputmethod.EditorInfo.class
                        && method.getParameterTypes()[1] == boolean.class) {
                    module.hook(method)
                            .setPriority(XposedInterface.PRIORITY_DEFAULT)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object editorArg = chain.getArg(0);
                                if (editorArg instanceof android.view.inputmethod.EditorInfo) {
                                    android.view.inputmethod.EditorInfo ei = (android.view.inputmethod.EditorInfo) editorArg;
                                    AudioRecorderManager.setInputFieldSensitive(SessionClipboard.isSensitiveField(ei.inputType, ei.imeOptions));
                                }
                                boolean restarting = (boolean) chain.getArg(1);
                                if (restarting && AudioRecorderManager.getInstance().isRecording()) {
                                    if (AudioRecorderManager.getInstance().hasPendingUtterance()) {
                                        Log.i(TAG, "onStartInput(restarting=true): host app sent message, stopping voice session.");
                                        AudioRecorderManager.getInstance().stopSessionOnEditorCleared();
                                    }
                                }
                                return chain.proceed();
                            });
                }
            }
            Log.i(TAG, "Hooked KeyboardService lifecycle successfully");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook KeyboardService: " + t.getMessage());
        }
    }
}
