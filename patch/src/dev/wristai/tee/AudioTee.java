package dev.wristai.tee;

import android.content.Context;
import android.os.Environment;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Two-way bridge between Huawei Health's HiAI voice path and the companion.
 *
 *  - send(byte[]) is called from dqb.writeAudio([B)V with PCM 16k/16bit/mono.
 *    It streams the PCM to 127.0.0.1:8766 (adb reverse -> Mac companion) and
 *    falls back to a file in Health's external files dir.
 *
 *  - A tiny loopback server on 127.0.0.1:8767 accepts JSON lines
 *    {"asr":"...","text":"..."} from the companion and injects the text into
 *    the watch AI Voice UI via Loae.a(asr, text).
 *
 * PoC only: synchronous socket/file writes on the audio thread, no queue.
 */
public final class AudioTee {
    private static final Object LOCK = new Object();
    private static final int PCM_PORT = 8766;
    private static final int ANSWER_PORT = 8767;

    private static OutputStream pcmOut;
    private static long lastPcmTry;
    private static FileOutputStream fileOut;
    private static boolean initialized;
    private static boolean serverStarted;
    private static long chunks;
    private static boolean firstLogged;
    private static boolean socketLogged;

    private AudioTee() {
    }

    public static void send(byte[] data) {
        if (data == null || data.length == 0) {
            return;
        }
        if (!firstLogged) {
            firstLogged = true;
            android.util.Log.i("WristAI", "tee first chunk len=" + data.length);
        }
        ensureServer();
        synchronized (LOCK) {
            if (!writePcm(data)) {
                writeFile(data);
            }
            chunks++;
            if (chunks % 250 == 0) {
                android.util.Log.i("WristAI", "tee chunks=" + chunks + " socket=" + (pcmOut != null));
            }
        }
    }

    private static void ensureServer() {
        if (serverStarted) {
            return;
        }
        serverStarted = true;
        Thread t = new Thread(() -> {
            try (ServerSocket server = new ServerSocket()) {
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), ANSWER_PORT), 8);
                while (true) {
                    Socket socket = server.accept();
                    Thread client = new Thread(() -> handleAnswer(socket), "wristai-answer");
                    client.setDaemon(true);
                    client.start();
                }
            } catch (Throwable ignored) {
                // Port busy or process shutting down: stay silent.
            }
        }, "wristai-answer-server");
        t.setDaemon(true);
        t.start();
    }

    private static void handleAnswer(Socket socket) {
        try (Socket s = socket;
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                String asr = "";
                String text = line;
                try {
                    JSONObject json = new JSONObject(line);
                    asr = json.optString("asr", "");
                    text = json.optString("text", line);
                } catch (Throwable ignored) {
                    // Plain text is accepted too.
                }
                inject(asr, text);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void inject(String asr, String text) {
        if ((asr == null || asr.isEmpty()) && (text == null || text.isEmpty())) {
            return;
        }
        String safeAsr = asr == null ? "" : asr;
        String safeText = text == null ? "" : text;
        if (injectViaDex(safeAsr, safeText)) {
            return;
        }
        ClassLoader[] loaders = new ClassLoader[]{
                ClassLoader.getSystemClassLoader(),
                AudioTee.class.getClassLoader(),
                Thread.currentThread().getContextClassLoader()
        };
        Throwable last = null;
        for (String name : new String[]{"oae", "Loae"}) {
            for (ClassLoader loader : loaders) {
                if (loader == null) {
                    continue;
                }
                try {
                    Class<?> target = Class.forName(name, false, loader);
                    target.getMethod("a", String.class, String.class)
                            .invoke(null, safeAsr, safeText);
                    android.util.Log.i("WristAI", "inject ok via " + name + " / " + loader);
                    return;
                } catch (Throwable t) {
                    last = t;
                }
            }
        }
        android.util.Log.e("WristAI", "inject failed", last);
    }

    /**
     * Optional hot-reload hook: if wristai_hook.dex is present in Health's
     * external files dir, load it in memory and let it perform the injection.
     * Lets us change the injection logic without reinstalling the APK.
     */
    private static boolean injectViaDex(String asr, String text) {
        try {
            File dir = resolveDir();
            if (dir == null) {
                return false;
            }
            File dex = new File(dir, "wristai_hook.dex");
            if (!dex.isFile() || dex.length() == 0) {
                return false;
            }
            byte[] bytes = readAll(dex);
            ClassLoader parent = AudioTee.class.getClassLoader();
            ClassLoader loader = new dalvik.system.InMemoryDexClassLoader(
                    ByteBuffer.wrap(bytes), parent);
            Class<?> hook = Class.forName("dev.wristai.hook.Injector", true, loader);
            Object result = hook.getMethod("inject", String.class, String.class)
                    .invoke(null, asr, text);
            android.util.Log.i("WristAI", "inject via dex: " + result);
            return true;
        } catch (Throwable t) {
            android.util.Log.w("WristAI", "inject dex failed: " + t);
            return false;
        }
    }

    private static byte[] readAll(File file) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(file);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static boolean writePcm(byte[] data) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (pcmOut == null && now - lastPcmTry > 1500) {
            lastPcmTry = now;
            try {
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), PCM_PORT), 500);
                socket.setTcpNoDelay(true);
                pcmOut = socket.getOutputStream();
                if (!socketLogged) {
                    socketLogged = true;
                    android.util.Log.i("WristAI", "tee socket connected");
                }
            } catch (Throwable t) {
                pcmOut = null;
                if (!socketLogged) {
                    socketLogged = true;
                    android.util.Log.w("WristAI", "tee socket failed: " + t);
                }
            }
        }
        if (pcmOut == null) {
            return false;
        }
        try {
            pcmOut.write(data);
            pcmOut.flush();
            return true;
        } catch (Throwable t) {
            try {
                pcmOut.close();
            } catch (Throwable ignored) {
            }
            pcmOut = null;
            return false;
        }
    }

    private static void writeFile(byte[] data) {
        try {
            if (!initialized) {
                initialized = true;
                File dir = resolveDir();
                if (dir != null) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                    fileOut = new FileOutputStream(new File(dir, "voice_tee.pcm"), true);
                }
            }
            if (fileOut != null) {
                fileOut.write(data);
                fileOut.flush();
            }
        } catch (Throwable ignored) {
        }
    }

    private static File resolveDir() {
        try {
            Class<?> app = Class.forName("com.huawei.hwcommonmodel.application.BaseApplication");
            Object ctx = app.getMethod("getContext").invoke(null);
            if (ctx instanceof Context) {
                return ((Context) ctx).getExternalFilesDir(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) {
                return new File(ext, "Android/data/com.huawei.health/files");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
