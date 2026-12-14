package com.nitro.swiftkeywhisper;

import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;

import androidx.annotation.NonNull;

import com.nitro.swiftkeywhisper.audio.EarconPlayer;
import com.nitro.swiftkeywhisper.config.ConfigManager;
import com.nitro.swiftkeywhisper.hook.SpeechRecognizerHook;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Modern LibXposed module entry (API 101/102).
 * Declared in: src/main/resources/META-INF/xposed/java_init.list
 */
public class MainHook extends XposedModule {
    public static final String TAG = "SwiftKeyWhisper";
    public static volatile MainHook INSTANCE;

    public static String getModuleApkPath() {
        if (INSTANCE != null) {
            try {
                return INSTANCE.getModuleApplicationInfo().sourceDir;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static final String TARGET_PKG_1 = "com.touchtype.swiftkey";
    private static final String TARGET_PKG_2 = "com.touchtype.swiftkey.beta";

    private static boolean isInitialized = false;

    @Override
    public void onModuleLoaded(@NonNull ModuleLoadedParam param) {
        log(Log.INFO, TAG, "Module loaded in: " + param.getProcessName() +
                " via " + getFrameworkName() + " (API " + getApiVersion() + ")");
    }

    @Override
    public void onPackageReady(@NonNull PackageReadyParam param) {
        if (!param.isFirstPackage()) return;

        String pkg = param.getPackageName();
        if (!TARGET_PKG_1.equals(pkg) && !TARGET_PKG_2.equals(pkg)) {
            return;
        }

        INSTANCE = this;
        log(Log.INFO, TAG, "Target package ready: " + pkg);

        try {
            // Hook Instrumentation.callApplicationOnCreate to reliably obtain Application Context
            Method callAppOnCreate = Instrumentation.class.getDeclaredMethod(
                    "callApplicationOnCreate", Application.class);

            hook(callAppOnCreate)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Application app = (Application) chain.getArg(0);
                        if (app != null && !isInitialized) {
                            Context context = app.getApplicationContext();
                            if (context != null) {
                                initialize(param.getClassLoader(), context);
                            }
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Failed hooking callApplicationOnCreate", t);
        }
    }

    private synchronized void initialize(ClassLoader classLoader, Context context) {
        if (isInitialized) {
            return;
        }
        // callApplicationOnCreate runs once per process, so there is no later retry: mark first.
        isInitialized = true;

        log(Log.INFO, TAG, "Initializing SwiftKeyWhisper modern LibXposed hooks...");

        // 1. Install hooks FIRST. Nothing below may prevent them (initHook swallows its own errors).
        SpeechRecognizerHook.initHook(this, classLoader, context);

        // 2. Config comes from RemotePreferences only (served by the framework daemon, works while
        // the device is still locked). Never read the host's credential-encrypted prefs here:
        // SwiftKey is Direct Boot aware and getSharedPreferences() throws before first unlock.
        ConfigManager config = ConfigManager.getInstance(null);
        try {
            SharedPreferences remotePrefs = getRemotePreferences(ConfigManager.PREFS_NAME);
            if (remotePrefs != null) {
                config.loadFromPreferences(remotePrefs);
                boolean hasKey = config.getApiKey() != null && !config.getApiKey().isEmpty();
                log(Log.INFO, TAG, "Loaded RemotePreferences (Has API key: " + hasKey + ")");

                remotePrefs.registerOnSharedPreferenceChangeListener((sp, key) -> {
                    log(Log.INFO, TAG, "RemotePreference key updated: " + key);
                    config.loadFromPreferences(sp);
                });
            } else {
                log(Log.WARN, TAG, "RemotePreferences not available, using default/cached config");
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Error loading RemotePreferences: " + t.getMessage(), t);
        }

        // 3. Host cache (credential-encrypted) is needed for earcons and the VAD model cache:
        // defer until the user has unlocked the device.
        runWhenUserUnlocked(context, () -> {
            try {
                EarconPlayer.getInstance(context);
                log(Log.INFO, TAG, "Pre-warmed EarconPlayer SoundPool");
            } catch (Throwable t) {
                log(Log.WARN, TAG, "Failed pre-warming EarconPlayer: " + t.getMessage());
            }
            try {
                new Thread(() -> com.nitro.swiftkeywhisper.audio.VoiceActivityDetector.prewarm(context), "SileroVadPrewarm").start();
            } catch (Throwable t) {
                log(Log.WARN, TAG, "Failed starting Silero VAD prewarm thread: " + t.getMessage());
            }
        });

        log(Log.INFO, TAG, "All hooks initialized successfully!");
    }

    private void runWhenUserUnlocked(Context context, Runnable task) {
        try {
            UserManager um = context.getSystemService(UserManager.class);
            if (um == null || um.isUserUnlocked()) {
                task.run();
                return;
            }
            log(Log.INFO, TAG, "User locked (Direct Boot): deferring earcon/VAD prewarm until unlock");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try { c.unregisterReceiver(this); } catch (Throwable ignored) {}
                    task.run();
                }
            };
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            log(Log.WARN, TAG, "runWhenUserUnlocked failed, running immediately: " + t.getMessage());
            try { task.run(); } catch (Throwable ignored) {}
        }
    }
}
