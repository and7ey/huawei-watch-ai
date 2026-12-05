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
        if ("alice".equals(Prefs.voiceProvider(ctx))) {
            if (speakAlice(ctx, text)) {
                return true;
            }
            Log.w(TAG, "alice voice failed, falling back to on-device TTS");
        }
        return speakAndroid(ctx, text);
    }

    /**
     * Voices arbitrary text (DeepSeek answer or Alice answer) with Alice's TTS.
     * The protocol returns Ogg/Opus 48 kHz; we decode it to PCM so it can go
     * through the same SCO path as the on-device TTS.
     */
    private boolean speakAlice(Context ctx, String text) {
        try {
            java.util.List<String> parts = dev.wristai.core.alice.AliceSession
                    .splitForSpeech(text, 700);
            if (parts.isEmpty()) {
                return false;
            }
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            int rate = 48000;
            int channels = 1;
            int index = 0;
            for (String part : parts) {
                long started = System.currentTimeMillis();
                byte[] ogg = Alice.tts(ctx, part, Prefs.aliceVoice(ctx));
                java.io.File file = new java.io.File(ctx.getCacheDir(), "alice_" + (index++) + ".ogg");
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                    out.write(ogg);
                }
                OggDecoder.Pcm pcm = OggDecoder.decode(file);
                rate = pcm.sampleRate;
                channels = pcm.channels;
                all.write(pcm.data);
                Log.i(TAG, "alice tts chunk " + ogg.length + " bytes in "
                        + (System.currentTimeMillis() - started) + " ms");
            }
            byte[] pcm = all.toByteArray();
            Log.i(TAG, "alice tts pcm " + pcm.length + " bytes " + rate + " Hz ch=" + channels);
            if (HelperPlayer.play(pcm, rate, channels)) {
                return true;
            }
            return ScoPlayer.play(ctx, pcm, rate, channels);
        } catch (Throwable t) {
            Log.w(TAG, "alice tts failed: " + t);
            return false;
        }
    }

    private boolean speakAndroid(Context ctx, String text) {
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
