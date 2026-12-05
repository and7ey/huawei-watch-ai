package dev.wristai.core.alice;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Tiny RFC 6455 WebSocket client over TLS.
 *
 * <p>Written from scratch so the same code runs on Android (no java.net.http) and on the JVM.
 * Supports text/binary frames, fragmentation, ping/pong and close.
 */
public final class WsClient implements AutoCloseable {

    public static final int OP_TEXT = 0x1;
    public static final int OP_BINARY = 0x2;
    public static final int OP_CLOSE = 0x8;
    public static final int OP_PING = 0x9;
    public static final int OP_PONG = 0xA;

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Random random = new Random();

    /** Hosts the app itself pins to fixed addresses (defpackage/vw3.java in com.yandex.aliceapp). */
    private static final Map<String, String> PINNED = new LinkedHashMap<>();

    static {
        PINNED.put("uniproxy.alice.yandex.net", "213.180.193.76");
        PINNED.put("voiceservices.yandex.net", "213.180.193.76");
    }

    private WsClient(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    public static WsClient connect(String url, Map<String, String> extraHeaders, int timeoutMs)
            throws IOException {
        try {
            return connectInternal(url, extraHeaders, timeoutMs, null);
        } catch (java.net.UnknownHostException dns) {
            // Emulators/restricted networks sometimes fail DNS for these hosts; the app pins IPs too.
            String host = URI.create(url).getHost();
            String ip = PINNED.get(host);
            if (ip == null) throw dns;
            try {
                return connectInternal(url, extraHeaders, timeoutMs, ip);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IOException("SHA-1 unavailable", e);
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 unavailable", e);
        }
    }

    private static WsClient connectInternal(String url, Map<String, String> extraHeaders, int timeoutMs,
                                            String forcedIp)
            throws IOException, java.security.NoSuchAlgorithmException {
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : ("wss".equals(scheme) ? 443 : 80);
        String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty()) ? "/" : uri.getRawPath();
        if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();

        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(forcedIp != null ? forcedIp : host, port), timeoutMs);
        raw.setSoTimeout(timeoutMs);
        Socket s = raw;
        if ("wss".equals(scheme)) {
            SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) f.createSocket(raw, host, port, true);
            SSLParameters params = ssl.getSSLParameters();
            params.setServerNames(java.util.Collections.singletonList(new javax.net.ssl.SNIHostName(host)));
            ssl.setSSLParameters(params);
            ssl.startHandshake();
            s = ssl;
        }

        byte[] keyBytes = new byte[16];
        new Random().nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);

        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        req.append("User-Agent: alisa-re/1.0 (Android)\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        req.append("\r\n");
        s.getOutputStream().write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
        s.getOutputStream().flush();

        String head = readHead(s.getInputStream());
        String status = head.split("\r\n", 2)[0];
        if (!status.contains(" 101")) {
            throw new IOException("WebSocket handshake failed: " + status);
        }
        String accept = null;
        for (String line : head.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) {
                accept = line.substring(idx + 1).trim();
            }
        }
        String expected = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1").digest(
                        (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
        if (accept == null || !accept.equals(expected)) {
            throw new IOException("WebSocket handshake: bad Sec-WebSocket-Accept");
        }
        WsClient ws = new WsClient(s);
        ws.socket.setSoTimeout(timeoutMs);
        return ws;
    }

    public static WsClient connect(String url, int timeoutMs) throws IOException {
        return connect(url, new LinkedHashMap<String, String>(), timeoutMs);
    }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) throw new EOFException("closed during handshake");
            buf.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = 0;
        }
        return buf.toString("ISO-8859-1");
    }

    public synchronized void sendText(String text) throws IOException {
        sendFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8), 0);
    }

    public synchronized void sendBinary(byte[] data) throws IOException {
        sendFrame(OP_BINARY, data, 0);
    }

    private void sendFrame(int opcode, byte[] payload, int rsv) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x80 | rsv | opcode);
        int len = payload.length;
        if (len < 126) {
            frame.write(0x80 | len);
        } else if (len < 65536) {
            frame.write(0x80 | 126);
            frame.write(len >> 8);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) frame.write((int) (((long) len >> (8 * i)) & 0xFF));
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask, 0, 4);
        for (int i = 0; i < len; i++) frame.write(payload[i] ^ mask[i & 3]);
        out.write(frame.toByteArray());
        out.flush();
    }

    /** Reads one complete application message. Returns {opcode, payload}. */
    public synchronized Frame readMessage() throws IOException {
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        int msgOp = -1;
        while (true) {
            int b0 = in.read();
            if (b0 < 0) throw new EOFException("socket closed");
            int b1 = in.read();
            if (b1 < 0) throw new EOFException("socket closed");
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) {
                len = ((long) in.read() << 8) | in.read();
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | in.read();
            }
            byte[] mask = null;
            if (masked) {
                mask = readFully(4);
            }
            byte[] payload = readFully((int) len);
            if (mask != null) {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            }
            if (opcode == OP_PING) {
                sendFrame(OP_PONG, payload, 0);
                continue;
            }
            if (opcode == OP_PONG) continue;
            if (opcode == OP_CLOSE) {
                try {
                    sendFrame(OP_CLOSE, new byte[0], 0);
                } catch (IOException ignored) {
                }
                return new Frame(OP_CLOSE, payload);
            }
            if (opcode != 0) msgOp = opcode;
            acc.write(payload, 0, payload.length);
            if (fin) {
                return new Frame(msgOp == -1 ? OP_BINARY : msgOp, acc.toByteArray());
            }
        }
    }

    private byte[] readFully(int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new EOFException("socket closed");
            off += r;
        }
        return buf;
    }

    public void setSoTimeout(int ms) throws IOException {
        socket.setSoTimeout(ms);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    public static final class Frame {
        public final int opcode;
        public final byte[] payload;

        Frame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }

        public String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "Frame(op=%d,%dB)", opcode, payload.length);
        }
    }
}
