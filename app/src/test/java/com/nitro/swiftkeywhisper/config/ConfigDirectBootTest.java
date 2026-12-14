package com.nitro.swiftkeywhisper.config;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Regression: SwiftKey is Direct Boot aware, so its process can start before the user
 * unlocks the device. Credential-encrypted storage then throws IllegalStateException from
 * Context.getSharedPreferences(); this used to abort MainHook.initialize() and leave the
 * module permanently inactive for that process.
 */
public class ConfigDirectBootTest {

    private static Context lockedContext() {
        return new ContextWrapper(null) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                throw new IllegalStateException(
                        "SharedPreferences in credential encrypted storage are not available until after user is unlocked");
            }
        };
    }

    @Test
    public void loadDoesNotThrowWhenCredentialStorageIsLocked() {
        ConfigManager config = new ConfigManager();
        config.load(lockedContext());
        assertEquals(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS, config.getAutoStopTimeoutMs());
        assertEquals(ConfigManager.DEFAULT_SILENCE_TIMEOUT_MS, config.getSilenceTimeoutMs());
    }

    @Test
    public void getInstanceReturnsDefaultsWhenCredentialStorageIsLocked() {
        ConfigManager.resetInstanceForTesting();
        ConfigManager config = ConfigManager.getInstance(lockedContext());
        assertNotNull(config);
        assertEquals(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS, config.getAutoStopTimeoutMs());
    }

    @Test
    public void hookProcessInstanceNeverTouchesLocalStorage() {
        ConfigManager.resetInstanceForTesting();
        // MainHook passes null: the host's credential-encrypted prefs must not be read at all.
        ConfigManager config = ConfigManager.getInstance(null);
        assertNotNull(config);
        assertEquals(ConfigManager.DEFAULT_AUTO_STOP_TIMEOUT_MS, config.getAutoStopTimeoutMs());
    }
}
