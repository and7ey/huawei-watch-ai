package dev.wristai.core;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Minimal RIFF/WAVE reader: enough to play bytes produced by TextToSpeech. */
final class Wav {
    final int sampleRate;
    final int channels;
    final byte[] pcm;

    private Wav(int sampleRate, int channels, byte[] pcm) {
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.pcm = pcm;
    }

    static Wav read(File file) throws Exception {
        byte[] all = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < all.length) {
                int n = in.read(all, off, all.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
        }
        if (all.length < 44 || all[0] != 'R' || all[1] != 'I' || all[2] != 'F' || all[3] != 'F') {
            throw new IllegalArgumentException("not a wav file");
        }
        int rate = 16000;
        int channels = 1;
        int dataStart = -1;
        int dataLen = 0;
        int pos = 12;
        ByteBuffer buf = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        while (pos + 8 <= all.length) {
            String id = new String(all, pos, 4, "US-ASCII");
            int size = buf.getInt(pos + 4);
            int body = pos + 8;
            if ("fmt ".equals(id) && body + 16 <= all.length) {
                channels = buf.getShort(body + 2) & 0xffff;
                rate = buf.getInt(body + 4);
            } else if ("data".equals(id)) {
                dataStart = body;
                dataLen = Math.min(size, all.length - body);
                break;
            }
            pos = body + size + (size & 1);
        }
        if (dataStart < 0 || dataLen <= 0) {
            throw new IllegalArgumentException("wav without data chunk");
        }
        byte[] pcm = new byte[dataLen];
        System.arraycopy(all, dataStart, pcm, 0, dataLen);
        return new Wav(rate, channels, pcm);
    }
}
