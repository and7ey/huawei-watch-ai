package dev.wristai.core;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Client for the privileged speaker daemon (speaker/shell ShellSpeak serve).
 *
 * The daemon runs as the shell user, so it may connect the watch's HFP profile
 * and open SCO. It listens on 127.0.0.1:8768 and accepts one SPEAK command per
 * connection, followed by raw 16-bit PCM.
 */
final class HelperPlayer {
    private static final String TAG = "WristAICore";
    static final int PORT = 8768;

    private HelperPlayer() {
    }

    static boolean available() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", PORT), 700);
            socket.setSoTimeout(1500);
            OutputStream out = socket.getOutputStream();
            out.write("PING\n".getBytes("UTF-8"));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), "UTF-8"));
            return "PONG".equals(reader.readLine());
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean play(byte[] pcm, int rate, int channels) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", PORT), 1500);
            socket.setSoTimeout(120000);
            OutputStream out = socket.getOutputStream();
            String head = "SPEAK " + pcm.length + " " + rate + " " + channels + "\n";
            out.write(head.getBytes("UTF-8"));
            out.write(pcm);
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), "UTF-8"));
            String reply = reader.readLine();
            Log.i(TAG, "helper reply: " + reply);
            return "DONE".equals(reply);
        } catch (Throwable t) {
            Log.w(TAG, "helper unavailable: " + t);
            return false;
        }
    }
}
