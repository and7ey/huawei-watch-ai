package dev.wristai.core;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.util.Log;

/**
 * Plays PCM into the watch speaker.
 *
 * The watch is an HFP hands-free unit, so the only way to reach its speaker is
 * the SCO link. Opening SCO needs the HFP profile to be up; if it is not, no
 * Bluetooth SCO device appears and we refuse to fall back to the phone speaker
 * (the user asked for audio from the watch).
 */
final class ScoPlayer {
    private static final String TAG = "WristAICore";

    private ScoPlayer() {
    }

    static boolean play(Context ctx, byte[] pcm, int rate, int channels) throws Exception {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            Log.w(TAG, "play: no audio manager");
            return false;
        }
        int previousMode = am.getMode();
        AudioTrack track = null;
        try {
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            am.setSpeakerphoneOn(false);
            am.startBluetoothSco();
            am.setBluetoothScoOn(true);
            AudioDeviceInfo sco = waitForSco(am, 4000);
            if (sco == null) {
                Log.w(TAG, "play: no SCO device (HFP profile down?)");
                return false;
            }
            Log.i(TAG, "play: sco device " + sco.getProductName());
            am.setCommunicationDevice(sco);

            int channelMask = channels == 2
                    ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO;
            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(channelMask)
                    .build();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            track = new AudioTrack.Builder()
                    .setContext(ctx)
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(16000)
                    .build();
            track.play();
            // A short lead-in absorbs SCO setup latency, otherwise the first
            // syllable is swallowed by the HFP link.
            byte[] pre = new byte[channels * 2 * rate / 8];  // 125 ms
            track.write(pre, 0, pre.length);
            int off = 0;
            int n = pcm.length & ~1;
            while (off < n) {
                int w = track.write(pcm, off, Math.min(3200, n - off));
                if (w <= 0) {
                    Log.w(TAG, "play: write returned " + w);
                    break;
                }
                off += w;
            }
            long totalFrames = (pre.length + off) / 2 / Math.max(1, channels);
            long deadline = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < deadline
                    && track.getPlaybackHeadPosition() < totalFrames) {
                Thread.sleep(100);
            }
            Thread.sleep(250);
            Log.i(TAG, "play: done bytes=" + off + " played=" + track.getPlaybackHeadPosition());
            return true;
        } finally {
            if (track != null) {
                try {
                    track.stop();
                } catch (Throwable ignored) {
                }
                track.release();
            }
            try {
                am.clearCommunicationDevice();
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
                am.setMode(previousMode);
            } catch (Throwable ignored) {
            }
        }
    }

    private static AudioDeviceInfo waitForSco(AudioManager am, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (AudioDeviceInfo device : am.getAvailableCommunicationDevices()) {
                if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    return device;
                }
            }
            Thread.sleep(100);
        }
        return null;
    }
}
