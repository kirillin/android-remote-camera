package local.nexuswatch.camera;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

public final class Settings {
    private static final String PREFS = "camera_settings";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_INTERVAL_MINUTES = "interval_minutes";
    private static final String KEY_LIMIT_MB = "limit_mb";
    private static final String KEY_QUALITY = "quality";
    private static final String KEY_PORT = "port";

    private final SharedPreferences preferences;

    public Settings(Context context) {
        preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public synchronized String token() {
        String token = preferences.getString(KEY_TOKEN, null);
        if (token == null) {
            token = generateToken();
            preferences.edit().putString(KEY_TOKEN, token).apply();
        }
        return token;
    }

    public synchronized String regenerateToken() {
        String token = generateToken();
        preferences.edit().putString(KEY_TOKEN, token).apply();
        return token;
    }

    public int intervalMinutes() {
        return preferences.getInt(KEY_INTERVAL_MINUTES, 0);
    }

    public int limitMb() {
        return preferences.getInt(KEY_LIMIT_MB, 1024);
    }

    public int quality() {
        return preferences.getInt(KEY_QUALITY, 70);
    }

    public int port() {
        return preferences.getInt(KEY_PORT, 8080);
    }

    public void update(Integer intervalMinutes, Integer limitMb, Integer quality) {
        SharedPreferences.Editor editor = preferences.edit();
        if (intervalMinutes != null) {
            editor.putInt(KEY_INTERVAL_MINUTES, clamp(intervalMinutes, 0, 1440));
        }
        if (limitMb != null) {
            editor.putInt(KEY_LIMIT_MB, clamp(limitMb, 16, 8192));
        }
        if (quality != null) {
            editor.putInt(KEY_QUALITY, clamp(quality, 40, 95));
        }
        editor.apply();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String generateToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format("%02x", value));
        }
        return result.toString();
    }
}
