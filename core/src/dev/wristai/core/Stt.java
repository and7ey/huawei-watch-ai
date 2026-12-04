package dev.wristai.core;

import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Speech-to-text with Vosk, fully on the phone (no Mac, no cloud).
 *
 * The model is shipped in assets/model-ru and unpacked to the app's external
 * files dir on first launch (StorageService skips the copy when the uuid file
 * matches, so later starts are instant).
 */
final class Stt {
    private static final String TAG = "WristAICore";
    private static final float SAMPLE_RATE = 16000.0f;

    private org.vosk.Model model;

    synchronized void init(android.content.Context ctx) throws Exception {
        if (model != null) {
            return;
        }
        long started = System.currentTimeMillis();
        String path = org.vosk.android.StorageService.sync(ctx, "model-ru", "model-ru");
        Log.i(TAG, "vosk model at " + path + " in "
                + (System.currentTimeMillis() - started) + " ms");
        model = new org.vosk.Model(path);
    }

    synchronized String transcribe(byte[] pcm) throws Exception {
        if (model == null) {
            throw new IllegalStateException("vosk model not loaded");
        }
        org.vosk.Recognizer rec = new org.vosk.Recognizer(model, SAMPLE_RATE);
        try {
            // acceptWaveForm(data, len) always reads from index 0 — len is a
            // length, not an offset, so feed the whole utterance in one call.
            rec.acceptWaveForm(pcm, pcm.length);
            String json = rec.getFinalResult();
            String text = new JSONObject(json).optString("text", "").trim();
            Log.i(TAG, "vosk " + pcm.length + " bytes -> " + json);
            return text;
        } finally {
            rec.close();
        }
    }
}
