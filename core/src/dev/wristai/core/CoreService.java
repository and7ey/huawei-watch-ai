package dev.wristai.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * On-phone replacement for the Mac bridge.
 *
 * Huawei Health streams the watch microphone PCM to 127.0.0.1:8766 (the tee
 * patched into Health); this service cuts it into utterances, runs Vosk, asks
 * DeepSeek, injects the answer text back into the AI Voice UI and speaks it on
 * the watch over SCO.
 */
public class CoreService extends Service {
    static final String TAG = "WristAICore";
    static final int PORT = 8766;
    private static final String CHANNEL = "wristai";
    private static final int NOTIFICATION_ID = 42;

    private static final int RATE = 16000;
    private static final int SAMPLE_WIDTH = 2;
    private static final int CHUNK = 3200;  // 100 ms
    private static final double SPEECH_RMS = 220;
    private static final double SILENCE_RMS = 140;
    private static final int SILENCE_CHUNKS = 8;
    private static final int PREROLL_CHUNKS = 3;
    private static final int MAX_SECONDS = 20;

    private final ExecutorService workers = Executors.newSingleThreadExecutor();
    private final Stt stt = new Stt();
    private final Tts tts = new Tts();
    private volatile boolean running;
    private static volatile boolean alive;
    private PowerManager.WakeLock wakeLock;

    /** True while the foreground service is alive (used by the UI). */
    public static boolean isRunning() {
        return alive;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        alive = true;
        startForeground(NOTIFICATION_ID, notification("запуск"));
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wristai:core");
            wakeLock.setReferenceCounted(false);
        }
        running = true;
        new Thread(this::serve, "wristai-server").start();
        new Thread(() -> {
            try {
                tts.init(this);
                stt.init(this);
                update("готов");
                Log.i(TAG, "ready");
            } catch (Throwable t) {
                Log.e(TAG, "init failed", t);
                update("ошибка инициализации");
            }
        }, "wristai-init").start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        alive = false;
        workers.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ server

    private void serve() {
        while (running) {
            try (ServerSocket server = new ServerSocket()) {
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 4);
                Log.i(TAG, "listening on " + PORT);
                while (running) {
                    Socket socket = server.accept();
                    Log.i(TAG, "health connected");
                    handle(socket);
                }
            } catch (Throwable t) {
                Log.w(TAG, "server: " + t);
                sleep(1000);
            }
        }
    }

    private void handle(Socket socket) {
        byte[] buf = new byte[CHUNK];
        ArrayDeque<byte[]> preroll = new ArrayDeque<>();
        java.io.ByteArrayOutputStream utterance = new java.io.ByteArrayOutputStream();
        boolean speaking = false;
        int silence = 0;
        long startedAt = 0;
        long total = 0;
        int pending = 0;
        byte[] accumulator = new byte[CHUNK * 2];
        try (InputStream in = socket.getInputStream()) {
            while (running) {
                int n = in.read(buf);
                if (n <= 0) {
                    break;
                }
                total += n;
                // Re-chunk the stream: read() is not guaranteed to return 3200.
                System.arraycopy(buf, 0, accumulator, pending, n);
                pending += n;
                int off = 0;
                while (pending - off >= CHUNK) {
                    byte[] chunk = Arrays.copyOfRange(accumulator, off, off + CHUNK);
                    off += CHUNK;
                    double level = rms(chunk);
                    if (!speaking) {
                        preroll.addLast(chunk);
                        while (preroll.size() > PREROLL_CHUNKS) {
                            preroll.removeFirst();
                        }
                        if (level > SPEECH_RMS) {
                            speaking = true;
                            silence = 0;
                            utterance.reset();
                            for (byte[] p : preroll) {
                                utterance.write(p, 0, p.length);
                            }
                            startedAt = System.currentTimeMillis();
                            Log.i(TAG, "speech start rms=" + Math.round(level));
                        }
                    } else {
                        utterance.write(chunk, 0, chunk.length);
                        if (level < SILENCE_RMS) {
                            silence++;
                        } else {
                            silence = 0;
                        }
                        boolean tooLong = System.currentTimeMillis() - startedAt > MAX_SECONDS * 1000L;
                        if (silence >= SILENCE_CHUNKS || tooLong) {
                            flush(utterance.toByteArray());
                            speaking = false;
                            silence = 0;
                            preroll.clear();
                            utterance.reset();
                        }
                    }
                }
                if (off > 0) {
                    System.arraycopy(accumulator, off, accumulator, 0, pending - off);
                    pending -= off;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "client: " + t);
        } finally {
            if (speaking && utterance.size() > 0) {
                flush(utterance.toByteArray());
            }
            Log.i(TAG, "health disconnected bytes=" + total);
        }
    }

    private void flush(byte[] pcm) {
        try {
            java.io.File dbg = new java.io.File(getExternalFilesDir(null), "last.pcm");
            java.io.FileOutputStream out = new java.io.FileOutputStream(dbg);
            out.write(pcm);
            out.close();
            Log.i(TAG, "utterance " + pcm.length + " bytes -> " + dbg);
        } catch (Throwable ignored) {
        }
        if (pcm.length < RATE * SAMPLE_WIDTH / 2) {
            Log.i(TAG, "drop short utterance " + pcm.length);
            return;
        }
        workers.execute(() -> answer(pcm));
    }

    private void answer(byte[] pcm) {
        String asr = "";
        // Keep the CPU awake only while a phrase is being processed; holding it
        // for the whole service lifetime is what made the phone hot.
        if (wakeLock != null) {
            wakeLock.acquire(4 * 60 * 1000L);
        }
        try {
            long started = System.currentTimeMillis();
            asr = stt.transcribe(pcm);
            Log.i(TAG, "stt " + (System.currentTimeMillis() - started) + " ms: " + asr);
            if (asr.isEmpty()) {
                return;
            }
            String reply = Llm.ask(this, asr);
            Log.i(TAG, "answer: " + reply);
            Injector.inject(this, asr, reply);
            // Huawei's own session can still end with "timeout" and overwrite
            // the line, so put our answer back a couple of times.
            reinject(asr, reply);
            if (Prefs.voiceEnabled(this)) {
                tts.speak(this, reply);
            } else {
                Log.i(TAG, "voice disabled, text only");
            }
        } catch (Throwable t) {
            Log.e(TAG, "answer failed", t);
            String message = "Не удалось получить ответ: " + t.getMessage();
            update("ошибка ответа");
            // Never leave the watch with an empty/suppressed answer.
            Injector.inject(this, asr, message);
        } finally {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        }
    }

    private void reinject(String asr, String reply) {
        new Thread(() -> {
            for (int delay : new int[]{7000, 16000}) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException exc) {
                    return;
                }
                Injector.inject(this, asr, reply);
            }
        }, "wristai-reinject").start();
    }

    // -------------------------------------------------------------- utilities

    private static double rms(byte[] data) {
        int n = data.length / 2;
        if (n == 0) {
            return 0;
        }
        double total = 0;
        for (int i = 0; i < n; i++) {
            int lo = data[2 * i] & 0xff;
            int hi = data[2 * i + 1];
            short s = (short) ((hi << 8) | lo);
            total += (double) s * s;
        }
        return Math.sqrt(total / n);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private Notification notification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "WristAI", NotificationManager.IMPORTANCE_MIN);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("WristAI")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .build();
    }

    private void update(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIFICATION_ID, notification(text));
    }

    static void start(Context ctx) {
        Intent intent = new Intent(ctx, CoreService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(intent);
        } else {
            ctx.startService(intent);
        }
    }
}
