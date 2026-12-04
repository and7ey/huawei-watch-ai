package dev.wristai.scotest;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Minimal diagnostic: can we open SCO to the paired Huawei watch and capture its mic?
 *
 * Not a product. Buttons are explicit so the user can see each step.
 */
public class MainActivity extends Activity {
    private static final String TAG = "SCO_TEST";
    private static final int REQ = 42;
    private static final int SAMPLE_RATE = 16000;

    private TextView logView;
    private BluetoothAdapter adapter;
    private BluetoothHeadset headset;
    private BluetoothDevice watch;
    private AudioManager audioManager;
    private volatile boolean recording;
    private volatile boolean scoConnected;
    private byte[] lastPcm;

    private final BroadcastReceiver scoReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            if (BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED.equals(intent.getAction())) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                log("SCO state changed: " + stateName(state));
                if (state == BluetoothHeadset.STATE_AUDIO_CONNECTED) {
                    scoConnected = true;
                } else if (state == BluetoothHeadset.STATE_AUDIO_DISCONNECTED) {
                    scoConnected = false;
                }
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        buildUi();
        requestNeededPermissions();
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        registerScoReceiver();
        findHeadset();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);

        TextView title = new TextView(this);
        title.setText("SCO / watch-mic test");
        title.setTextSize(20);
        title.setGravity(Gravity.START);
        root.addView(title);

        Button perms = new Button(this);
        perms.setText("1. Grant permissions");
        perms.setOnClickListener(v -> requestNeededPermissions());
        root.addView(perms);

        Button find = new Button(this);
        find.setText("2. Find connected headset");
        find.setOnClickListener(v -> findHeadset());
        root.addView(find);

        Button connectHfp = new Button(this);
        connectHfp.setText("2b. Connect HFP to watch");
        connectHfp.setOnClickListener(v -> connectHfp());
        root.addView(connectHfp);

        Button auto = new Button(this);
        auto.setText("2c. Auto: wait HFP + record");
        auto.setOnClickListener(v -> autoWaitHfpAndRecord());
        root.addView(auto);

        Button autoVc = new Button(this);
        autoVc.setText("2d. Auto: HFP + virtual call + record");
        autoVc.setOnClickListener(v -> autoVirtualCall());
        root.addView(autoVc);

        Button sco = new Button(this);
        sco.setText("3. Open SCO + record 10 s");
        sco.setOnClickListener(v -> openScoAndRecord());
        root.addView(sco);

        Button stop = new Button(this);
        stop.setText("Stop");
        stop.setOnClickListener(v -> recording = false);
        root.addView(stop);

        Button play = new Button(this);
        play.setText("4. Play recorded audio to watch");
        play.setOnClickListener(v -> playRecorded());
        root.addView(play);

        Button tone = new Button(this);
        tone.setText("Play 1 kHz tone to watch");
        tone.setOnClickListener(v -> playTone());
        root.addView(tone);

        Button closeSco = new Button(this);
        closeSco.setText("Close SCO");
        closeSco.setOnClickListener(v -> closeSco());
        root.addView(closeSco);

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextIsSelectable(true);
        logView.setPadding(0, 24, 0, 24);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void requestNeededPermissions() {
        String[] wanted = new String[]{
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS
        };
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(wanted, REQ);
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.BLUETOOTH_CONNECT
            }, REQ);
        }
    }

    private boolean hasPerm(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void findHeadset() {
        if (adapter == null) {
            log("No BluetoothAdapter");
            return;
        }
        if (!hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) {
            log("BLUETOOTH_CONNECT not granted");
            return;
        }
        adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile != BluetoothProfile.HEADSET) return;
                headset = (BluetoothHeadset) proxy;
                try {
                    List<BluetoothDevice> devices = headset.getConnectedDevices();
                    log("Connected HFP devices: " + devices.size());
                    watch = null;
                    for (BluetoothDevice d : devices) {
                        String name = safeName(d);
                        boolean vr = false;
                        try { vr = headset.isVoiceRecognitionSupported(d); } catch (Exception ignored) {}
                        log("  " + name + " [" + d.getAddress() + "] voiceRecognition=" + vr);
                        if (watch == null) watch = d;
                        if (isWatchName(name)) watch = d;
                    }
                    if (watch == null) {
                        log("No connected HFP device; looking among bonded devices...");
                        for (BluetoothDevice d : adapter.getBondedDevices()) {
                            String name = safeName(d);
                            log("  bonded: " + name + " [" + d.getAddress() + "]");
                            if (isWatchName(name)) {
                                watch = d;
                                break;
                            }
                        }
                    }
                    if (watch != null) {
                        log("Selected: " + safeName(watch) + " [" + watch.getAddress() + "]");
                        log("HFP connected=" + isHfpConnected(watch));
                    } else {
                        log("Watch not found among bonded devices");
                    }
                } catch (SecurityException e) {
                    log("SecurityException: " + e);
                }
            }

            @Override public void onServiceDisconnected(int profile) {
                log("Headset proxy disconnected");
            }
        }, BluetoothProfile.HEADSET);
    }

    private boolean isWatchName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("gt 6") || n.contains("watch gt") || n.contains("huawei watch");
    }

    private boolean isHfpConnected(BluetoothDevice d) {
        try {
            return headset != null && headset.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void connectHfp() {
        if (headset == null || watch == null) {
            log("Find the headset first");
            return;
        }
        log("--- connectHfp ---");
        try {
            Method m = BluetoothHeadset.class.getMethod("connect", BluetoothDevice.class);
            Object r = m.invoke(headset, watch);
            log("BluetoothHeadset.connect -> " + r);
        } catch (Throwable t) {
            log("connect failed: " + t);
            try {
                Method m = BluetoothHeadset.class.getMethod("setPriority", BluetoothDevice.class, int.class);
                Object r = m.invoke(headset, watch, 100);
                log("setPriority(100) -> " + r);
            } catch (Throwable t2) {
                log("setPriority failed: " + t2);
            }
        }
        new Thread(() -> {
            for (int i = 0; i < 10; i++) {
                SystemClock.sleep(500);
                boolean c = isHfpConnected(watch);
                log("HFP connected check " + i + ": " + c);
                if (c) break;
            }
        }, "hfp-connect").start();
    }

    private void autoVirtualCall() {
        if (headset == null || watch == null) {
            log("Find the headset first");
            return;
        }
        log("--- autoVirtualCall: toggle Phone calls now ---");
        new Thread(() -> {
            long end = SystemClock.elapsedRealtime() + 30000;
            while (SystemClock.elapsedRealtime() < end) {
                try {
                    List<BluetoothDevice> ds = headset.getConnectedDevices();
                    if (ds != null && !ds.isEmpty()) {
                        log("HFP appeared; starting virtual call SCO");
                        try {
                            Method m = BluetoothHeadset.class.getMethod("setActiveDevice", BluetoothDevice.class);
                            log("setActiveDevice -> " + m.invoke(headset, watch));
                        } catch (Throwable t) {
                            log("setActiveDevice failed: " + t);
                        }
                        try {
                            Method m = BluetoothHeadset.class.getMethod("startScoUsingVirtualVoiceCall");
                            log("startScoUsingVirtualVoiceCall -> " + m.invoke(headset));
                        } catch (Throwable t) {
                            log("virtual call failed: " + t);
                        }
                        try {
                            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                            audioManager.setBluetoothScoOn(true);
                            audioManager.startBluetoothSco();
                        } catch (Throwable ignored) {}
                        SystemClock.sleep(1500);
                        record10s();
                        return;
                    }
                } catch (Throwable t) {
                    log("virtual wait error: " + t);
                }
                SystemClock.sleep(250);
            }
            log("Auto virtual call timed out");
        }, "auto-vc").start();
    }

    private void autoWaitHfpAndRecord() {
        if (headset == null || watch == null) {
            log("Find the headset first");
            return;
        }
        log("--- autoWaitHfpAndRecord: toggle Phone calls now ---");
        new Thread(() -> {
            long end = SystemClock.elapsedRealtime() + 30000;
            boolean started = false;
            while (SystemClock.elapsedRealtime() < end && !started) {
                try {
                    List<BluetoothDevice> ds = headset.getConnectedDevices();
                    if (ds != null && !ds.isEmpty()) {
                        log("HFP appeared: " + ds.size());
                        started = true;
                        openScoAndRecord();
                        return;
                    }
                    boolean vr = headset.startVoiceRecognition(watch);
                    if (vr) log("startVoiceRecognition(true) while waiting");
                } catch (Throwable t) {
                    log("wait error: " + t);
                }
                try {
                    audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    audioManager.startBluetoothSco();
                } catch (Throwable ignored) {}
                SystemClock.sleep(300);
            }
            if (!started) log("Auto wait timed out; HFP never appeared");
        }, "auto-hfp").start();
    }

    private void openScoAndRecord() {
        if (headset == null || watch == null) {
            log("Find the headset first");
            return;
        }
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            log("RECORD_AUDIO not granted");
            return;
        }
        recording = true;
        scoConnected = false;
        log("--- openScoAndRecord ---");
        log("AudioManager mode before: " + audioManager.getMode()
                + " scoOn=" + audioManager.isBluetoothScoOn()
                + " scoAvailableOffCall=" + audioManager.isBluetoothScoAvailableOffCall());

        try {
            // Some builds need the active device set before starting VR.
            try {
                Method m = BluetoothHeadset.class.getMethod("setActiveDevice", BluetoothDevice.class);
                Object r = m.invoke(headset, watch);
                log("setActiveDevice -> " + r);
            } catch (Throwable t) {
                log("setActiveDevice failed: " + t);
            }

            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setBluetoothScoOn(true);
            audioManager.startBluetoothSco();
            log("startBluetoothSco called");

            boolean vr = headset.startVoiceRecognition(watch);
            log("startVoiceRecognition -> " + vr);
        } catch (Throwable t) {
            log("SCO start failed: " + t);
        }

        // Give SCO time to come up, then record regardless (some devices don't broadcast).
        new Thread(() -> {
            SystemClock.sleep(2500);
            log("SCO connected flag before record: " + scoConnected
                    + " isBluetoothScoOn=" + audioManager.isBluetoothScoOn());
            record10s();
        }, "sco-record").start();
    }

    private void record10s() {
        int min = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) min = 2048;
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, min * 4);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                log("AudioRecord init failed");
                return;
            }
            AudioDeviceInfo scoIn = findAudioDevice(true);
            if (scoIn != null) {
                boolean ok = rec.setPreferredDevice(scoIn);
                log("setPreferredDevice(input " + scoIn.getType() + ") -> " + ok);
            } else {
                log("No TYPE_BLUETOOTH_SCO input device; recording default mic");
            }
            rec.startRecording();
            log("Recording 10 s... speak into the watch now");

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[min];
            long start = SystemClock.elapsedRealtime();
            while (recording && SystemClock.elapsedRealtime() - start < 10000) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) out.write(buf, 0, n);
            }
            rec.stop();
            lastPcm = out.toByteArray();
            File f = new File(getExternalFilesDir(null), "sco_record.wav");
            writeWav(f, lastPcm, SAMPLE_RATE, 1, 16);
            log("Recorded " + lastPcm.length + " bytes -> " + f.getAbsolutePath());
            log("RMS: " + rms(lastPcm));
        } catch (Throwable t) {
            log("record failed: " + t);
        } finally {
            if (rec != null) {
                try { rec.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private void playRecorded() {
        if (lastPcm == null || lastPcm.length == 0) {
            log("Nothing recorded yet");
            return;
        }
        playPcm(lastPcm);
    }

    private void playTone() {
        int n = SAMPLE_RATE; // 1 second
        byte[] pcm = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            short s = (short) (Math.sin(2 * Math.PI * 1000 * i / SAMPLE_RATE) * 12000);
            pcm[i * 2] = (byte) (s & 0xff);
            pcm[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
        }
        playPcm(pcm);
    }

    private void playPcm(byte[] pcm) {
        try {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setBluetoothScoOn(true);
            audioManager.startBluetoothSco();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(4096, pcm.length))
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            AudioDeviceInfo scoOut = findAudioDevice(false);
            if (scoOut != null) {
                boolean ok = track.setPreferredDevice(scoOut);
                log("setPreferredDevice(output " + scoOut.getType() + ") -> " + ok);
            } else {
                log("No TYPE_BLUETOOTH_SCO output; playing on default output");
            }
            track.write(pcm, 0, pcm.length);
            track.play();
            log("Playing " + pcm.length + " bytes");
            SystemClock.sleep(Math.max(1000, pcm.length * 1000L / (SAMPLE_RATE * 2)));
            track.stop();
            track.release();
        } catch (Throwable t) {
            log("play failed: " + t);
        }
    }

    private AudioDeviceInfo findAudioDevice(boolean input) {
        int dir = input ? AudioManager.GET_DEVICES_INPUTS : AudioManager.GET_DEVICES_OUTPUTS;
        for (AudioDeviceInfo d : audioManager.getDevices(dir)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return d;
        }
        return null;
    }

    private void closeSco() {
        recording = false;
        try {
            if (headset != null && watch != null) headset.stopVoiceRecognition(watch);
        } catch (Throwable ignored) {}
        try {
            audioManager.stopBluetoothSco();
            audioManager.setBluetoothScoOn(false);
            audioManager.setMode(AudioManager.MODE_NORMAL);
        } catch (Throwable ignored) {}
        scoConnected = false;
        log("SCO closed");
    }

    private void registerScoReceiver() {
        IntentFilter f = new IntentFilter(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(scoReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(scoReceiver, f);
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closeSco();
        try { unregisterReceiver(scoReceiver); } catch (Throwable ignored) {}
        if (adapter != null && headset != null) {
            try { adapter.closeProfileProxy(BluetoothProfile.HEADSET, headset); } catch (Throwable ignored) {}
        }
    }

    private static String safeName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null ? "unknown" : n;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String stateName(int s) {
        switch (s) {
            case BluetoothHeadset.STATE_AUDIO_CONNECTED: return "CONNECTED(12)";
            case BluetoothHeadset.STATE_AUDIO_CONNECTING: return "CONNECTING(11)";
            case BluetoothHeadset.STATE_AUDIO_DISCONNECTED: return "DISCONNECTED(10)";
            default: return String.valueOf(s);
        }
    }

    private static double rms(byte[] pcm) {
        if (pcm == null || pcm.length < 2) return 0;
        long sum = 0;
        int n = pcm.length / 2;
        for (int i = 0; i < n; i++) {
            short s = (short) ((pcm[i * 2] & 0xff) | (pcm[i * 2 + 1] << 8));
            sum += (long) s * s;
        }
        return Math.sqrt((double) sum / n);
    }

    private static void writeWav(File f, byte[] pcm, int rate, int channels, int bits) {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            int dataLen = pcm.length;
            int byteRate = rate * channels * bits / 8;
            int blockAlign = channels * bits / 8;
            fos.write("RIFF".getBytes());
            writeIntLE(fos, 36 + dataLen);
            fos.write("WAVE".getBytes());
            fos.write("fmt ".getBytes());
            writeIntLE(fos, 16);
            writeShortLE(fos, 1);
            writeShortLE(fos, channels);
            writeIntLE(fos, rate);
            writeIntLE(fos, byteRate);
            writeShortLE(fos, blockAlign);
            writeShortLE(fos, bits);
            fos.write("data".getBytes());
            writeIntLE(fos, dataLen);
            fos.write(pcm);
        } catch (Throwable t) {
            Log.e(TAG, "writeWav", t);
        }
    }

    private static void writeIntLE(FileOutputStream fos, int v) throws java.io.IOException {
        fos.write(v & 0xff);
        fos.write((v >> 8) & 0xff);
        fos.write((v >> 16) & 0xff);
        fos.write((v >> 24) & 0xff);
    }

    private static void writeShortLE(FileOutputStream fos, int v) throws java.io.IOException {
        fos.write(v & 0xff);
        fos.write((v >> 8) & 0xff);
    }

    private void log(String s) {
        Log.i(TAG, s);
        runOnUiThread(() -> {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            logView.append(ts + "  " + s + "\n");
        });
    }
}
