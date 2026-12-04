package dev.wristai.core;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings: DeepSeek key and whether answers are spoken on the watch. */
final class Prefs {
    private static final String FILE = "wristai";
    private static final String KEY_DEEPSEEK = "deepseek_key";
    private static final String KEY_VOICE = "voice_enabled";

    private Prefs() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /**
     * Key lookup: the value saved in the app UI wins; otherwise a
     * deepseek_key.txt dropped into the app's external files dir
     * (/sdcard/Android/data/dev.wristai.core/files/) is used, which is handy
     * for adb-based setup.
     */
    static String deepseek(Context ctx) {
        String key = prefs(ctx).getString(KEY_DEEPSEEK, "");
        if (key != null && !key.trim().isEmpty()) {
            return key.trim();
        }
        try {
            java.io.File file = new java.io.File(ctx.getExternalFilesDir(null), "deepseek_key.txt");
            if (file.isFile()) {
                byte[] raw = new byte[(int) file.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                    int off = 0;
                    while (off < raw.length) {
                        int n = in.read(raw, off, raw.length - off);
                        if (n <= 0) {
                            break;
                        }
                        off += n;
                    }
                }
                return new String(raw, "UTF-8").trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static void setDeepseek(Context ctx, String key) {
        prefs(ctx).edit().putString(KEY_DEEPSEEK, key == null ? "" : key.trim()).apply();
    }

    static boolean voiceEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_VOICE, true);
    }

    static void setVoiceEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_VOICE, enabled).apply();
    }
}
