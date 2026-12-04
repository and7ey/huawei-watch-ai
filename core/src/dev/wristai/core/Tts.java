package dev.wristai.core;

import android.content.Context;
import android.os.Build;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Android TTS (Russian) rendered to a WAV and played over SCO. */
final class Tts {
    private static final String TAG = "WristAICore";

    private final Object lock = new Object();
    private TextToSpeech engine;
    private boolean ready;
    private CountDownLatch utterance;

    synchronized void init(Context ctx) {
        if (engine != null) {
            return;
        }
        final CountDownLatch init = new CountDownLatch(1);
        TextToSpeech created = new TextToSpeech(ctx.getApplicationContext(), status -> {
            if (status == TextToSpeech.SUCCESS) {
                synchronized (lock) {
                    int result = engine.setLanguage(new Locale("ru", "RU"));
                    ready = result != TextToSpeech.LANG_MISSING_DATA
                            && result != TextToSpeech.LANG_NOT_SUPPORTED;
                    Log.i(TAG, "tts init langResult=" + result + " ready=" + ready);
                }
            } else {
                Log.w(TAG, "tts init failed status=" + status);
            }
            init.countDown();
        });
        synchronized (lock) {
            engine = created;
            created.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utteranceId) {
                }

                @Override
                public void onDone(String utteranceId) {
                    CountDownLatch latch = utterance;
                    if (latch != null) {
                        latch.countDown();
                    }
                }

                @Override
                public void onError(String utteranceId) {
                    Log.w(TAG, "tts onError " + utteranceId);
                    CountDownLatch latch = utterance;
                    if (latch != null) {
                        latch.countDown();
                    }
                }
            });
        }
        try {
            init.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    boolean speak(Context ctx, String text) {
        init(ctx);
        synchronized (lock) {
            if (!ready || engine == null) {
                Log.w(TAG, "tts not ready");
                return false;
            }
        }
        File wav = new File(ctx.getCacheDir(), "answer.wav");
        if (wav.exists() && !wav.delete()) {
            Log.w(TAG, "tts: cannot delete old file");
        }
        CountDownLatch latch = new CountDownLatch(1);
        utterance = latch;
        long started = System.currentTimeMillis();
        int result;
        synchronized (lock) {
            result = engine.synthesizeToFile(text, null, wav, "answer");
        }
        if (result != TextToSpeech.SUCCESS) {
            Log.w(TAG, "synthesizeToFile failed " + result);
            return false;
        }
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                Log.w(TAG, "tts timeout");
                return false;
            }
        } catch (InterruptedException ignored) {
        }
        utterance = null;
        Log.i(TAG, "tts ready in " + (System.currentTimeMillis() - started) + " ms, "
                + wav.length() + " bytes");
        try {
            Wav parsed = Wav.read(wav);
            Log.i(TAG, "tts wav " + parsed.sampleRate + " Hz channels=" + parsed.channels);
            // Preferred path: the privileged daemon connects HFP and plays over
            // SCO. Fallback: do it ourselves, which only works when the HFP
            // profile happens to be up already.
            if (HelperPlayer.play(parsed.pcm, parsed.sampleRate, parsed.channels)) {
                return true;
            }
            return ScoPlayer.play(ctx, parsed.pcm, parsed.sampleRate, parsed.channels);
        } catch (Exception exc) {
            Log.w(TAG, "tts playback failed: " + exc);
            return false;
        }
    }
}
