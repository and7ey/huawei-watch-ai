package dev.wristai.core;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Delivers the answer into the watch AI Voice UI through the Health patch. */
final class Injector {
    private static final String TAG = "WristAICore";
    static final String ACTION = "dev.wristai.INJECT";
    static final String HEALTH = "com.huawei.health";

    private Injector() {
    }

    static void inject(Context ctx, String asr, String text) {
        Intent intent = new Intent(ACTION);
        intent.setPackage(HEALTH);
        intent.putExtra("asr", asr);
        intent.putExtra("text", text);
        ctx.sendBroadcast(intent);
        Log.i(TAG, "inject -> " + HEALTH + " chars=" + text.length());
    }
}
