package dev.wristai.tee;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.util.Log;

/**
 * Lives in the main com.huawei.health process (classes50.dex) and injects text
 * into the watch AI Voice UI by calling the app's own display path:
 *
 *     Loae.a(displayAsr, displayText)   // -> DeviceCommand serviceId 0x31
 *
 * The class is loaded by the application class loader, which is the same loader
 * that loaded classes11.dex (where Loae lives), so the reflective lookup works
 * even though the HiAi plugin process cannot see Health classes.
 *
 * Delivery: adb shell am broadcast -a dev.wristai.INJECT --es text "..."
 * or from the future Android companion app:
 *     sendBroadcast(new Intent("dev.wristai.INJECT").setPackage("com.huawei.health")...)
 */
public final class WristAiReceiver extends BroadcastReceiver {
    public static final String ACTION_INJECT = "dev.wristai.INJECT";
    public static final String ACTION_PING = "dev.wristai.PING";
    public static final String ACTION_SUPPRESS_ON = "dev.wristai.SUPPRESS_ON";
    public static final String ACTION_SUPPRESS_OFF = "dev.wristai.SUPPRESS_OFF";

    /**
     * When true, the built-in assistant's answer is dropped in
     * Loab.processTts before it is shown/spoken; our own answer is injected
     * separately. Default on: the English cloud answer must not flash on screen.
     */
    private static volatile boolean suppressHuawei = true;

    /** Called from the patched Loab.processTts (classes11.dex). */
    public static boolean isHuaweiAnswerSuppressed() {
        return suppressHuawei;
    }

    private static final String TAG = "WristAI";
    private static volatile boolean registered;
    private static volatile boolean skipped;
    private static String lastText = "";
    private static long lastAt;

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? null : intent.getAction();
            if (ACTION_SUPPRESS_ON.equals(action) || ACTION_SUPPRESS_OFF.equals(action)) {
                suppressHuawei = ACTION_SUPPRESS_ON.equals(action);
                Log.i(TAG, "suppress huawei answer=" + suppressHuawei);
                return;
            }
            String text = ACTION_PING.equals(action)
                    ? "PING: AI Voice injection works."
                    : intent.getStringExtra("text");
            String asr = intent.getStringExtra("asr");
            if (text == null) {
                text = "";
            }
            if (asr == null) {
                asr = "";
            }
            long now = android.os.SystemClock.elapsedRealtime();
            if (text.equals(lastText) && now - lastAt < 2500) {
                Log.i(TAG, "receiver duplicate ignored");
                return;
            }
            lastText = text;
            lastAt = now;
            Log.i(TAG, "receiver asr=" + asr + " text=" + text);
            Class<?> target = findLoae();
            target.getMethod("a", String.class, String.class).invoke(null, asr, text);
            Log.i(TAG, "receiver inject ok");
        } catch (Throwable t) {
            Log.e(TAG, "receiver inject failed", t);
        }
    }

    /**
     * The display class is `oae` in the default package (descriptor `Loae;`,
     * source oae.smali in classes11.dex). Note: "Loae" is the type
     * descriptor, not the binary name — Class.forName needs "oae".
     */
    private static Class<?> findLoae() throws ClassNotFoundException {
        ClassLoader own = WristAiReceiver.class.getClassLoader();
        ClassLoader[] loaders = new ClassLoader[]{
                own,
                Thread.currentThread().getContextClassLoader(),
                ClassLoader.getSystemClassLoader(),
        };
        for (ClassLoader cl : loaders) {
            if (cl == null) {
                continue;
            }
            try {
                Class<?> c = Class.forName("oae", true, cl);
                Log.i(TAG, "oae found via " + cl);
                return c;
            } catch (Throwable t) {
                Log.w(TAG, "oae not via " + cl + ": " + t);
            }
        }
        throw new ClassNotFoundException("oae");
    }

    /** One-shot loader diagnostics, logged after successful registration. */
    private static void diag() {
        ClassLoader cl = WristAiReceiver.class.getClassLoader();
        Log.i(TAG, "diag loader=" + cl + " parent=" + (cl == null ? null : cl.getParent()));
        String[] names = new String[]{
                "com.huawei.health.HealthApplication",
                "com.huawei.haf.application.BaseApplication",
                "com.huawei.hwdevice.phoneprocess.mgr.hwvoicekitmgr.HwControlLocalAppHelper",
                "oae",
        };
        for (String n : names) {
            try {
                Class<?> c = Class.forName(n, false, cl);
                Log.i(TAG, "diag " + n + " ok loader=" + c.getClassLoader());
            } catch (Throwable t) {
                Log.w(TAG, "diag " + n + " fail: " + t);
            }
        }
    }

    /**
     * Health only offers the watch AI Voice when the phone language is in its
     * supported list (en/es/fr/de/it/ms/pl/ar). Russian is not, so the entry
     * disappears. The feature gate reads Locale.getDefault(), so present the
     * process as en-GB; the UI itself keeps the system configuration.
     *
     * Toggle: adb shell settings put global wristai_locale_spoof 0|1 (default 1)
     */
    public static void applyLocaleOverride(Context context) {
        try {
            int enabled = android.provider.Settings.Global.getInt(
                    context.getContentResolver(), "wristai_locale_spoof", 1);
            if (enabled == 0) {
                return;
            }
            java.util.Locale current = java.util.Locale.getDefault();
            if (!"en".equals(current.getLanguage())) {
                java.util.Locale.setDefault(java.util.Locale.UK);
                Log.i(TAG, "locale spoof " + current + " -> " + java.util.Locale.getDefault());
            }
        } catch (Throwable t) {
            Log.w(TAG, "locale spoof failed", t);
        }
    }

    /**
     * Language that Health sends to the watch ("phone language" sync).
     *
     * The watch hides its AI Voice app unless the phone reports a supported
     * language. Default en-GB; set settings global wristai_watch_language ""
     * to disable and use the real phone language again.
     */
    public static String watchLanguage(Context context, String fallback) {
        try {
            String forced = android.provider.Settings.Global.getString(
                    context.getContentResolver(), "wristai_watch_language");
            if (forced == null) {
                forced = "en-GB";
            }
            if (forced.isEmpty()) {
                Log.i(TAG, "watch language real=" + fallback);
                return fallback;
            }
            Log.i(TAG, "watch language " + fallback + " -> " + forced);
            return forced;
        } catch (Throwable t) {
            Log.w(TAG, "watch language failed", t);
            return fallback;
        }
    }

    /**
     * Country code passed to the HiAi voice kit. Empty by default; set
     * settings global wristai_country GB to try a supported country.
     */
    public static String country(Context context, String fallback) {
        try {
            String forced = android.provider.Settings.Global.getString(
                    context.getContentResolver(), "wristai_country");
            if (forced == null || forced.isEmpty()) {
                Log.i(TAG, "country real=" + fallback);
                return fallback;
            }
            Log.i(TAG, "country " + fallback + " -> " + forced);
            return forced;
        } catch (Throwable t) {
            Log.w(TAG, "country failed", t);
            return fallback;
        }
    }

    /**
     * Called from HealthApplication.attachBaseContext (primary hook) and from
     * the patched Loae.<clinit> (fallback); safe to call many times.
     */
    public static void ensureRegistered(Context context) {
        if (context == null) {
            return;
        }
        applyLocaleOverride(context);
        if (registered || skipped) {
            return;
        }
        synchronized (WristAiReceiver.class) {
            if (registered || skipped) {
                return;
            }
            try {
                String process = android.app.Application.getProcessName();
                if (process == null || !process.equals(context.getPackageName())) {
                    skipped = true;
                    Log.i(TAG, "receiver skipped in " + process);
                    return;
                }
                IntentFilter filter = new IntentFilter();
                filter.addAction(ACTION_INJECT);
                filter.addAction(ACTION_PING);
                filter.addAction(ACTION_SUPPRESS_ON);
                filter.addAction(ACTION_SUPPRESS_OFF);
                // 2 == Context.RECEIVER_EXPORTED (API 33+); ignored/other on older APIs.
                context.registerReceiver(new WristAiReceiver(), filter, 2);
                registered = true;
                Log.i(TAG, "receiver registered in " + process);
                diag();
            } catch (Throwable t) {
                Log.e(TAG, "receiver register failed", t);
            }
        }
    }
}
