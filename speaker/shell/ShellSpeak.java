import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Set;

/**
 * One-shot "speak on the watch" helper, run as the shell user.
 *
 * Why it exists: the watch is an HFP hands-free unit, so its speaker only gets
 * audio over the SCO link, and that link requires the HFP profile to be up.
 * A normal app cannot connect the profile (BluetoothHeadset.connect needs
 * BLUETOOTH_PRIVILEGED), but the shell user has that permission, so we run this
 * tiny process with `app_process` instead of installing a privileged app.
 *
 * Usage (on the device):
 *   CLASSPATH=/data/local/tmp/wristai/shellspeak.dex \
 *       app_process /system/bin ShellSpeak <wav-url|tone> [seconds]
 */
public final class ShellSpeak {
    private static final String TAG = "WristAIShellSpeak";

    public static void main(String[] args) {
        String target = args.length > 0 ? args[0] : "tone";
        int seconds = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        try {
            exemptHiddenApis();
            Context sys = systemContext();
            Context ctx;
            try {
                ctx = shellContext(sys);
            } catch (Throwable t) {
                log("shell context failed: " + t + " - using system context");
                ctx = sys;
            }
            log("context ok: " + (ctx != null) + " pkg=" + ctx.getPackageName());
            try {
                // Normally done by system_server; sets BluetoothServiceManager's
                // static instance so BluetoothAdapter can reach the stack.
                Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
                        .getMethod("registerServiceWrappers").invoke(null);
                log("bluetooth service wrappers registered");
            } catch (Throwable t) {
                log("bluetooth wrapper init failed: " + (t.getCause() != null ? t.getCause() : t));
                try {
                    Class<?> bsmClass = Class.forName("android.os.BluetoothServiceManager");
                    Object bsm = bsmClass.getDeclaredConstructor().newInstance();
                    Class.forName("android.bluetooth.BluetoothFrameworkInitializer")
                            .getMethod("setBluetoothServiceManager", bsmClass)
                            .invoke(null, bsm);
                    log("bluetooth service manager injected: " + bsm);
                } catch (Throwable t2) {
                    log("service manager inject failed: " + t2);
                }
            }

            if ("introspect".equals(target)) {
                introspect(ctx);
                System.exit(0);
            }
            Bluetooth bt = new Bluetooth();
            boolean hfp = bt.connectWatch(ctx);
            log("hfp connected=" + hfp);
            if ("connect".equals(target)) {
                System.exit(0);
            }
            if ("serve".equals(target)) {
                serve(ctx, bt);
                return;
            }
            if ("sco".equals(target)) {
                openSco(ctx, seconds);
                System.exit(0);
            }

            byte[] pcm = "tone".equals(target) ? tone(seconds) : download(target);
            log("pcm bytes=" + (pcm == null ? -1 : pcm.length));

            play(ctx, pcm);
            bt.close();
            log("done");
        } catch (Throwable t) {
            log("FATAL " + t);
            t.printStackTrace(System.out);
        }
        System.exit(0);
    }

    // ---------------------------------------------------------------- plumbing

    private static void log(String msg) {
        System.out.println(TAG + ": " + msg);
        System.out.flush();
        // The daemon's stdout is usually discarded, so mirror to logcat.
        try {
            android.util.Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    /** app_process is not an "app", but be explicit in case the platform checks. */
    private static void exemptHiddenApis() {
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Object rt = vm.getMethod("getRuntime").invoke(null);
            vm.getMethod("setHiddenApiExemptions", String[].class)
                    .invoke(rt, (Object) new String[]{"L"});
            log("hidden api exemptions set");
        } catch (Throwable t) {
            log("hidden api exemption failed: " + t);
        }
    }

    private static Context systemContext() throws Exception {
        // ActivityThread's constructor creates a Handler, which needs a Looper.
        Class.forName("android.os.Looper").getMethod("prepareMainLooper").invoke(null);
        Class<?> at = Class.forName("android.app.ActivityThread");
        Method systemMain = at.getDeclaredMethod("systemMain");
        systemMain.setAccessible(true);
        Object thread = systemMain.invoke(null);
        Method getSystemContext = at.getDeclaredMethod("getSystemContext");
        getSystemContext.setAccessible(true);
        return (Context) getSystemContext.invoke(thread);
    }

    /**
     * A Context whose package is com.android.shell (already running as uid 2000).
     *
     * Both audio and bluetooth attribute calls to a package name; the plain
     * system context pretends to be "android" under uid 2000, which audioserver
     * rejects and which may make service lookups fail.
     */
    private static Context shellContext(Context sys) throws Exception {
        Class<?> atClass = Class.forName("android.app.ActivityThread");
        Object thread = atClass.getMethod("currentActivityThread").invoke(null);
        Object info = sys.getPackageManager()
                .getApplicationInfo("com.android.shell", 0);
        Class<?> compatClass = Class.forName("android.content.res.CompatibilityInfo");
        Object compat = compatClass.getField("DEFAULT_COMPATIBILITY_INFO").get(null);
        Method getPackageInfoNoCheck = atClass.getDeclaredMethod("getPackageInfoNoCheck",
                Class.forName("android.content.pm.ApplicationInfo"), compatClass);
        getPackageInfoNoCheck.setAccessible(true);
        Object loadedApk = getPackageInfoNoCheck.invoke(thread, info, compat);
        Class<?> ciClass = Class.forName("android.app.ContextImpl");
        Method createAppContext = null;
        for (Method m : ciClass.getDeclaredMethods()) {
            if ("createAppContext".equals(m.getName()) && m.getParameterCount() >= 2) {
                createAppContext = m;
                break;
            }
        }
        if (createAppContext == null) {
            throw new NoSuchMethodException("ContextImpl.createAppContext");
        }
        createAppContext.setAccessible(true);
        Object[] invokeArgs = new Object[createAppContext.getParameterCount()];
        invokeArgs[0] = thread;
        invokeArgs[1] = loadedApk;
        for (int i = 2; i < invokeArgs.length; i++) {
            invokeArgs[i] = null;
        }
        return (Context) createAppContext.invoke(null, invokeArgs);
    }

    private static void introspect(Context ctx) {
        for (String name : new String[]{
                "android.media.AudioAttributes$Builder",
                "android.media.AudioTrack$Builder",
                "android.media.AudioTrack",
                "android.media.AudioAttributes"}) {
            try {
                Class<?> c = Class.forName(name);
                log("== " + name);
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (m.getName().toLowerCase().contains("context")
                            || m.getName().toLowerCase().contains("attribution")
                            || m.getName().equals("build")) {
                        log("  m " + m);
                    }
                }
            } catch (Throwable t) {
                log("== " + name + " -> " + t);
            }
        }
        for (String name : new String[]{
                "android.os.BluetoothServiceManager",
                "android.bluetooth.BluetoothFrameworkInitializer",
                "android.bluetooth.IBluetoothManager",
                "android.bluetooth.IBluetooth",
                "android.bluetooth.BluetoothHeadset",
                "android.bluetooth.BluetoothAdapter",
                "android.bluetooth.BluetoothHeadset"}) {
            try {
                Class<?> c = Class.forName(name);
                log("== " + name);
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    String n = m.getName().toLowerCase();
                    if (name.contains("IBluetooth")
                            && !(n.contains("audio") || n.contains("voice")
                                 || n.contains("sco") || n.contains("active")
                                 || n.contains("profile"))) {
                        continue;
                    }
                    log("  m " + java.lang.reflect.Modifier.toString(m.getModifiers()) + " " + m);
                }
                for (java.lang.reflect.Constructor<?> k : c.getDeclaredConstructors()) {
                    log("  c " + k);
                }
            } catch (Throwable t) {
                log("== " + name + " -> " + t);
            }
        }
    }

    // ---------------------------------------------------------------- bluetooth

    private static final class Bluetooth {
        private Object adapter;
        private Object headset;
        private Object device;
        private Object ibt;
        private Object attr;

        boolean connectWatch(Context ctx) throws Exception {
            // The deprecated BluetoothAdapter.getDefaultAdapter() needs an app
            // context, so go through the manager service instead.
            Class<?> managerClass = Class.forName("android.bluetooth.BluetoothManager");
            Object manager = ctx.getSystemService("bluetooth");
            log("bluetooth service=" + (manager == null ? "null" : manager.getClass().getName()));
            if (manager != null) {
                for (java.lang.reflect.Field f : manager.getClass().getDeclaredFields()) {
                    f.setAccessible(true);
                    try {
                        log("  field " + f.getName() + "=" + f.get(manager));
                    } catch (Throwable t) {
                        log("  field " + f.getName() + " ? " + t);
                    }
                }
            }
            if (manager == null) {
                manager = ctx.getSystemService(managerClass);
                log("bluetooth service (class)="
                        + (manager == null ? "null" : manager.getClass().getName()));
            }
            if (manager == null || !managerClass.isInstance(manager)) {
                log("no bluetooth manager");
                return false;
            }
            Class<?> adapterClass = Class.forName("android.bluetooth.BluetoothAdapter");
            adapter = managerClass.getMethod("getAdapter").invoke(manager);
            log("adapter(mgr)=" + adapter);
            if (adapter == null) {
                try {
                    Class<?> ibmClass = Class.forName("android.bluetooth.IBluetoothManager");
                    Class<?> stubClass = Class.forName("android.bluetooth.IBluetoothManager$Stub");
                    Object binder = Class.forName("android.os.ServiceManager")
                            .getMethod("getService", String.class)
                            .invoke(null, "bluetooth_manager");
                    Object ibm = stubClass.getMethod("asInterface",
                            Class.forName("android.os.IBinder")).invoke(null, binder);
                    java.lang.reflect.Constructor<?> ctor =
                            adapterClass.getDeclaredConstructor(ibmClass, Context.class);
                    ctor.setAccessible(true);
                    adapter = ctor.newInstance(ibm, ctx);
                    log("adapter(manual)=" + adapter);
                } catch (Throwable t) {
                    log("manual adapter failed: " + t);
                }
            }
            for (java.lang.reflect.Constructor<?> c : adapterClass.getDeclaredConstructors()) {
                log("  adapter ctor " + c);
            }
            for (java.lang.reflect.Method m : managerClass.getDeclaredMethods()) {
                if (m.getName().contains("dapter")) {
                    log("  manager method " + m);
                }
            }
            if (adapter == null) {
                Class<?> vm = Class.forName("android.os.ServiceManager");
                Object binder = vm.getMethod("getService", String.class).invoke(null, "bluetooth_manager");
                log("binder=" + binder);
                try {
                    adapter = adapterClass.getMethod("getDefaultAdapter").invoke(null);
                    log("adapter(static)=" + adapter);
                } catch (Throwable t) {
                    log("static failed: " + t);
                }
            }
            if (adapter == null) {
                log("no bluetooth adapter");
                return false;
            }
            Set<?> bonded = (Set<?>) adapterClass.getMethod("getBondedDevices").invoke(adapter);
            for (Object d : bonded) {
                String name = (String) d.getClass().getMethod("getName").invoke(d);
                if (name != null && name.toUpperCase().contains("WATCH")) {
                    device = d;
                    log("watch=" + name);
                    break;
                }
            }
            if (device == null) {
                log("watch not bonded");
                return false;
            }

            for (java.lang.reflect.Field f : adapterClass.getDeclaredFields()) {
                f.setAccessible(true);
                try {
                    Object v = f.get(adapter);
                    if (v != null && !(v instanceof Boolean) && !(v instanceof Integer)
                            && !(v instanceof String)) {
                        log("adapter field " + f.getName() + "=" + v.getClass().getName());
                    }
                } catch (Throwable ignored) {
                }
            }
            // Talk to the stack through IBluetooth directly: the profile-proxy
            // helpers need binder callbacks that a bare app_process cannot host.
            Object ibt;
            try {
                Class<?> imClass = Class.forName("android.bluetooth.IBluetoothManager");
                Class<?> imStub = Class.forName("android.bluetooth.IBluetoothManager$Stub");
                Class<?> cbClass = Class.forName("android.bluetooth.IBluetoothManagerCallback");
                final android.os.Binder token = new android.os.Binder();
                Object cb = java.lang.reflect.Proxy.newProxyInstance(
                        ShellSpeak.class.getClassLoader(),
                        new Class<?>[]{cbClass},
                        (p2, m2, a2) -> "asBinder".equals(m2.getName()) ? token : null);
                Object binder = Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class)
                        .invoke(null, "bluetooth_manager");
                Object ibm = imStub.getMethod("asInterface",
                        Class.forName("android.os.IBinder")).invoke(null, binder);
                Object ibinder = imClass.getMethod("registerAdapter", cbClass)
                        .invoke(ibm, cb);
                ibt = Class.forName("android.bluetooth.IBluetooth$Stub")
                        .getMethod("asInterface", Class.forName("android.os.IBinder"))
                        .invoke(null, ibinder);
                log("IBluetooth=" + ibt);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                log("IBluetooth failed: " + cause);
                return false;
            }

            attr = ctx.getAttributionSource();
            this.ibt = ibt;
            Class<?> ibtClass = Class.forName("android.bluetooth.IBluetooth");
            Class<?> attrClass = Class.forName("android.content.AttributionSource");
            Class<?> devClass = Class.forName("android.bluetooth.BluetoothDevice");
            try {
                int st = (Integer) ibtClass.getMethod("getProfileConnectionState",
                        int.class, attrClass).invoke(ibt, 1, attr);
                log("hfp state via IBluetooth=" + st);
                if (st == 2) {
                    log("hfp already up");
                    activate();
                    return true;
                }
                Object r = ibtClass.getMethod("connectAllEnabledProfiles", devClass, attrClass)
                        .invoke(ibt, device, attr);
                log("connectAllEnabledProfiles -> " + r);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                log("connectAllEnabledProfiles failed: " + cause);
            }
            for (int i = 0; i < 50; i++) {
                Thread.sleep(100);
                try {
                    int st = (Integer) ibtClass.getMethod("getProfileConnectionState",
                            int.class, attrClass).invoke(ibt, 1, attr);
                    if (st == 2) {
                        log("hfp up after " + (i + 1) * 100 + " ms");
                        activate();
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            return false;
        }

        /**
         * Makes the watch the active HFP device.
         *
         * Without this, HeadsetService keeps mActiveDevice == null and the audio
         * policy has no reason to create a SCO output device, so startBluetoothSco()
         * silently routes to the phone speaker instead.
         */
        private void activate() throws Exception {
            Class<?> ibtClass = Class.forName("android.bluetooth.IBluetooth");
            Class<?> attrClass = Class.forName("android.content.AttributionSource");
            Class<?> devClass = Class.forName("android.bluetooth.BluetoothDevice");
            try {
                Object r = ibtClass.getMethod("setActiveDevice", devClass, int.class, attrClass)
                        .invoke(ibt, device, 1, attr);
                log("setActiveDevice(HEADSET) -> " + r);
                Object active = ibtClass.getMethod("getActiveDevices", int.class, attrClass)
                        .invoke(ibt, 1, attr);
                log("active HFP devices=" + active);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                log("setActiveDevice failed: " + cause);
            }
        }

        private int connectedCount() throws Exception {
            List<?> devices = (List<?>) headset.getClass().getMethod("getConnectedDevices")
                    .invoke(headset);
            return devices == null ? 0 : devices.size();
        }

        void close() {
            try {
                if (headset != null && adapter != null) {
                    adapter.getClass()
                            .getMethod("closeProfileProxy", int.class,
                                    Class.forName("android.bluetooth.BluetoothProfile"))
                            .invoke(adapter, 1, headset);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Holds the SCO (call) link open so another process can play into it.
     * MODE_IN_CALL is what Huawei's own ScoUtils uses; the audio server only
     * creates the SCO output device in call mode.
     */
    private static void openSco(Context ctx, int seconds) {
        try {
            AudioManager am;
            java.lang.reflect.Constructor<AudioManager> ctor =
                    AudioManager.class.getDeclaredConstructor(Context.class);
            ctor.setAccessible(true);
            am = ctor.newInstance(ctx);
            for (java.lang.reflect.Field f : AudioManager.class.getDeclaredFields()) {
                if (f.getType() == Context.class) {
                    f.setAccessible(true);
                    f.set(am, ctx);
                }
            }
            log("mode before=" + am.getMode());
            am.setMode(AudioManager.MODE_IN_CALL);
            log("mode after=" + am.getMode());
            am.startBluetoothSco();
            am.setBluetoothScoOn(true);
            for (int i = 0; i < 40; i++) {
                Thread.sleep(100);
                AudioDeviceInfo d = scoDevice(am);
                if (d != null) {
                    log("sco device after " + (i + 1) * 100 + " ms: " + describe(d));
                    am.setCommunicationDevice(d);
                    break;
                }
            }
            log("scoOn=" + am.isBluetoothScoOn()
                    + " comm=" + describe(am.getCommunicationDevice()));
            Thread.sleep(Math.max(1, seconds) * 1000L);
            log("closing sco");
            am.clearCommunicationDevice();
            am.setBluetoothScoOn(false);
            am.stopBluetoothSco();
            am.setMode(AudioManager.MODE_NORMAL);
        } catch (Throwable t) {
            log("openSco failed: " + (t.getCause() != null ? t.getCause() : t));
        }
    }

    /**
     * Long-lived mode: the app connects to 127.0.0.1:8768 and asks for audio.
     *
     * The app cannot connect the HFP profile itself (BLUETOOTH_PRIVILEGED), so
     * this process keeps the profile + active device up and plays PCM for it.
     *
     * Protocol: one line per command, then binary payload for SPEAK.
     *   PING                      -> PONG
     *   CONNECT                   -> OK
     *   SPEAK <bytes> <rate> <ch> -> DONE / ERR
     */
    private static void serve(Context ctx, Bluetooth bt) throws Exception {
        java.net.ServerSocket server = new java.net.ServerSocket();
        server.setReuseAddress(true);
        server.bind(new java.net.InetSocketAddress(
                java.net.InetAddress.getByName("127.0.0.1"), 8768), 4);
        log("serve on 8768");
        while (true) {
            java.net.Socket socket = server.accept();
            try {
                java.io.InputStream in = socket.getInputStream();
                java.io.OutputStream out = socket.getOutputStream();
                String line = readLine(in);
                if (line == null) {
                    continue;
                }
                log("cmd: " + line);
                if (line.startsWith("PING")) {
                    out.write("PONG\n".getBytes("UTF-8"));
                    out.flush();
                } else if (line.startsWith("CONNECT")) {
                    boolean ok = bt.connectWatch(ctx);
                    out.write((ok ? "OK\n" : "ERR hfp\n").getBytes("UTF-8"));
                    out.flush();
                } else if (line.startsWith("SPEAK")) {
                    String[] parts = line.split(" ");
                    int len = Integer.parseInt(parts[1]);
                    int rate = parts.length > 2 ? Integer.parseInt(parts[2]) : 16000;
                    int channels = parts.length > 3 ? Integer.parseInt(parts[3]) : 1;
                    byte[] pcm = readFully(in, len);
                    if (pcm == null) {
                        out.write("ERR short\n".getBytes("UTF-8"));
                        out.flush();
                        continue;
                    }
                    try {
                        bt.connectWatch(ctx);
                        playPcm(ctx, pcm, rate, channels);
                        out.write("DONE\n".getBytes("UTF-8"));
                    } catch (Throwable t) {
                        log("speak failed: " + t);
                        out.write(("ERR " + t + "\n").getBytes("UTF-8"));
                    }
                    out.flush();
                } else {
                    out.write("ERR cmd\n".getBytes("UTF-8"));
                    out.flush();
                }
            } catch (Throwable t) {
                log("client: " + t);
            } finally {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String readLine(java.io.InputStream in) throws Exception {
        java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();
        while (true) {
            int c = in.read();
            if (c < 0) {
                return line.size() == 0 ? null : line.toString("UTF-8");
            }
            if (c == '\n') {
                return line.toString("UTF-8");
            }
            if (c != '\r') {
                line.write(c);
            }
        }
    }

    private static byte[] readFully(java.io.InputStream in, int len) throws Exception {
        byte[] data = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(data, off, len - off);
            if (n <= 0) {
                return null;
            }
            off += n;
        }
        return data;
    }

    // ------------------------------------------------------------------- audio

    private static void play(Context ctx, byte[] pcm) throws Exception {
        playPcm(ctx, pcm, 16000, 1);
    }

    private static void playPcm(Context ctx, byte[] pcm, int rate, int channels) throws Exception {
        if (pcm == null || pcm.length == 0) {
            log("nothing to play");
            return;
        }
        AudioManager am;
        try {
            java.lang.reflect.Constructor<AudioManager> ctor =
                    AudioManager.class.getDeclaredConstructor(Context.class);
            ctor.setAccessible(true);
            am = ctor.newInstance(ctx);
        } catch (Throwable t) {
            log("AudioManager ctor failed: " + t);
            am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        }
        log("audio manager=" + am);
        try {
            int max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL);
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0);
            log("voice call volume=" + am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
                    + "/" + max);
        } catch (Throwable t) {
            log("volume failed: " + t);
        }
        for (java.lang.reflect.Field f : AudioManager.class.getDeclaredFields()) {
            if (f.getType() == Context.class) {
                f.setAccessible(true);
                log("  am field " + f.getName() + "=" + f.get(am) + " -> ctx");
                f.set(am, ctx);
            }
        }
        AudioTrack track = null;
        try {
            am.setMode(AudioManager.MODE_IN_CALL);
            AudioDeviceInfo sco = scoDevice(am);
            log("sco device before=" + describe(sco));
            am.startBluetoothSco();
            am.setBluetoothScoOn(true);
            for (int i = 0; i < 50 && !am.isBluetoothScoOn(); i++) {
                Thread.sleep(100);
            }
            for (int i = 0; i < 40; i++) {
                if (scoDevice(am) != null) {
                    break;
                }
                Thread.sleep(100);
            }
            log("scoOn=" + am.isBluetoothScoOn());
            sco = scoDevice(am);
            log("sco device after=" + describe(sco)
                    + " comm=" + describe(am.getCommunicationDevice()));
            if (sco == null) {
                throw new IllegalStateException("no SCO device (HFP down)");
            }
            log("setCommunicationDevice -> " + am.setCommunicationDevice(sco));
            // SCO is bidirectional: without this the watch's own AI (and our
            // capturer) transcribes our TTS as a new question.
            try {
                am.setMicrophoneMute(true);
                log("microphone muted=" + am.isMicrophoneMute());
            } catch (Throwable t) {
                log("mic mute failed: " + t);
            }

            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(channels == 2
                            ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            track = new AudioTrack.Builder()
                    .setContext(ctx)
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(16000)
                    .build();
            track.play();
            byte[] pre = new byte[channels * 2 * rate / 8];  // 125 ms of silence
            track.write(pre, 0, pre.length);
            int off = 0;
            int n = pcm.length & ~1;
            while (off < n) {
                int w = track.write(pcm, off, Math.min(3200, n - off));
                if (w <= 0) {
                    log("write returned " + w);
                    break;
                }
                off += w;
            }
            int totalFrames = (pre.length + off) / 2;
            long deadline = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < deadline
                    && track.getPlaybackHeadPosition() < totalFrames) {
                Thread.sleep(100);
            }
            Thread.sleep(250);
            log("wrote=" + off + " played=" + track.getPlaybackHeadPosition()
                    + "/" + totalFrames);
        } finally {
            if (track != null) {
                try {
                    track.stop();
                } catch (Throwable ignored) {
                }
                track.release();
            }
            try {
                am.setMicrophoneMute(false);
            } catch (Throwable ignored) {
            }
            try {
                am.clearCommunicationDevice();
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
                am.setMode(AudioManager.MODE_NORMAL);
            } catch (Throwable ignored) {
            }
        }
    }

    private static AudioDeviceInfo scoDevice(AudioManager am) {
        for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return d;
            }
        }
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return d;
            }
        }
        return null;
    }

    private static String describe(AudioDeviceInfo d) {
        return d == null ? "null" : d.getType() + "/" + d.getProductName();
    }

    private static byte[] tone(int seconds) {
        int rate = 16000;
        int n = rate * seconds;
        byte[] out = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            short v = (short) (Math.sin(2 * Math.PI * 660 * i / rate) * 8000);
            out[2 * i] = (byte) (v & 0xff);
            out[2 * i + 1] = (byte) ((v >> 8) & 0xff);
        }
        return out;
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        try {
            log("http " + conn.getResponseCode());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
            in.close();
            return pcmFromWav(out.toByteArray());
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] pcmFromWav(byte[] wav) {
        if (wav.length < 12
                || wav[0] != 'R' || wav[1] != 'I' || wav[2] != 'F' || wav[3] != 'F') {
            return wav;
        }
        int pos = 12;
        while (pos + 8 <= wav.length) {
            int size = (wav[pos + 4] & 0xff)
                    | ((wav[pos + 5] & 0xff) << 8)
                    | ((wav[pos + 6] & 0xff) << 16)
                    | ((wav[pos + 7] & 0xff) << 24);
            String id = "" + (char) wav[pos] + (char) wav[pos + 1]
                    + (char) wav[pos + 2] + (char) wav[pos + 3];
            if ("data".equals(id)) {
                int start = pos + 8;
                int end = Math.min(start + size, wav.length);
                byte[] pcm = new byte[end - start];
                System.arraycopy(wav, start, pcm, 0, pcm.length);
                return pcm;
            }
            pos += 8 + size + (size & 1);
        }
        return new byte[0];
    }
}
