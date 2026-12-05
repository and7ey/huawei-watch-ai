package dev.wristai.core.alice;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Alice dialogue over the uniproxy WebSocket protocol.
 *
 * <p>Observed message shapes (JSON mode of the Alice protocol):
 * <pre>
 *   -> {"event":{"header":{"namespace":"System","name":"SynchronizeState","messageId":..,"streamId":1},
 *                "payload":{"uuid":..,"lang":"ru-RU","voice":"levitan","auth_token":"<OAuth>"}}}
 *   -> {"event":{"header":{"namespace":"Vins","name":"TextInput","messageId":..,"streamId":3},
 *                "payload":{"request":{"voice_session":false,
 *                                      "event":{"type":"text_input","text":"..."},
 *                                      "additional_options":{"oauth_token":"<OAuth>"}},
 *                           "application":{...}}}}
 *   <- {"directive":{"header":{"namespace":"Vins","name":"VinsResponse",...},"payload":{"response":{...}}}}
 *
 *   -> {"event":{"header":{"namespace":"TTS","name":"Generate","messageId":..},
 *                "payload":{"voice":"shitova.us","lang":"ru-RU","format":"audio/opus","text":"..."}}}
 *   <- {"directive":{"header":{"namespace":"TTS","name":"Speak","streamId":2,"refMessageId":..}}}
 *   <- <binary: 4-byte big-endian streamId + opus packet>*  ...  <- {"streamcontrol":{"streamId":2,"action":0}}
 * </pre>
 */
public final class AliceSession implements AutoCloseable {

    public static final String DEFAULT_URL = "wss://uniproxy.alice.yandex.net/uni.ws";
    public static final String DEFAULT_VOICE = "shitova.us";

    private final String url;
    private String oauthToken;
    private String sessionId;
    private WsClient ws;
    private String deviceUuid = UUID.randomUUID().toString();

    public AliceSession() {
        this(DEFAULT_URL, null);
    }

    public AliceSession(String url, String oauthToken) {
        this.url = url;
        this.oauthToken = oauthToken;
    }

    public void setOauthToken(String token) {
        this.oauthToken = token;
        this.sessionId = null;
    }

    public void connect() throws IOException {
        if (ws != null) return;
        ws = WsClient.connect(url, 15000);
    }

    @Override
    public void close() {
        if (ws != null) {
            ws.close();
            ws = null;
        }
    }

    public void synchronize() throws IOException {
        Map<String, Object> payload = Json.obj();
        payload.put("uuid", deviceUuid);
        payload.put("lang", "ru-RU");
        payload.put("voice", "levitan");
        payload.put("clientTime", isoNow());
        payload.put("timezone", TimeZone.getDefault().getID());
        if (oauthToken != null) payload.put("auth_token", oauthToken);
        send("System", "SynchronizeState", payload, UUID.randomUUID().toString(), 1);
    }

    /** Sends a text query and waits for the VinsResponse. */
    public Answer ask(String text, boolean voiceSession) throws IOException {
        if (ws == null) connect();
        String mid = UUID.randomUUID().toString();

        Map<String, Object> event = Json.obj();
        event.put("type", "text_input");
        event.put("text", text);

        Map<String, Object> request = Json.obj();
        request.put("voice_session", voiceSession);
        request.put("event", event);
        if (oauthToken != null) {
            Map<String, Object> opts = Json.obj();
            opts.put("oauth_token", oauthToken);
            request.put("additional_options", opts);
        }

        Map<String, Object> payload = Json.obj();
        payload.put("request", request);
        payload.put("application", applicationPayload());
        if (sessionId != null) {
            Map<String, Object> header = Json.obj();
            header.put("session_id", sessionId);
            payload.put("header", header);
        }

        send("Vins", "TextInput", payload, mid, 3);

        Answer answer = new Answer();
        long deadline = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < deadline) {
            WsClient.Frame frame;
            try {
                frame = ws.readMessage();
            } catch (SocketTimeoutException e) {
                break;
            }
            if (frame.opcode == WsClient.OP_CLOSE) break;
            if (frame.opcode != WsClient.OP_TEXT) continue;
            Map<String, Object> root = Json.asMap(Json.parse(frame.text()));
            Map<String, Object> directive = Json.asMap(root == null ? null : root.get("directive"));
            if (directive == null) continue;
            Map<String, Object> header = Json.asMap(directive.get("header"));
            if (header == null) continue;
            String ref = Json.str(header.get("refMessageId"), "");
            if (!mid.equals(ref)) continue;
            String name = Json.str(header.get("name"), "");
            if ("Error".equals(name) || "Failure".equals(name) || "EventException".equals(name)) {
                throw new IOException("server error: " + Json.write(directive.get("payload")));
            }
            if ("VinsResponse".equals(name)) {
                Map<String, Object> body = Json.asMap(directive.get("payload"));
                Map<String, Object> response = Json.asMap(body == null ? null : body.get("response"));
                if (response == null) throw new IOException("no VinsResponse payload");
                Map<String, Object> respHeader = Json.asMap(response.get("header"));
                String sid = Json.str(respHeader == null ? null : respHeader.get("session_id"), null);
                if (sid != null && !sid.isEmpty()) sessionId = sid;
                answer.text = Json.str(response.get("answer"), null);
                answer.raw = response;
                answer.cards = cardTexts(response);
                if ((answer.text == null || answer.text.isEmpty()) && !answer.cards.isEmpty()) {
                    answer.text = answer.cards.get(0);
                }
                return answer;
            }
        }
        throw new IOException("timeout waiting for VinsResponse");
    }

    /**
     * The Alice voice turn: sends an Ogg/Opus utterance and returns both the recognised text
     * and the answer, exactly as the official app does.
     *
     * <pre>
     *   -> {"event":{"header":{"namespace":"Vins","name":"VoiceInput","messageId":..,"streamId":3},
     *                "payload":{"request":{"voice_session":true,"event":{"type":"voice_input"}},
     *                           "application":{...}}}}
     *   -> <binary: 4-byte BE streamId + Ogg/Opus bytes>*
     *   -> {"streamcontrol":{"streamId":3,"action":0,"reason":0,"messageId":..}}
     *   <- ASR.Result  (recognition[0].normalized, endOfUtt)
     *   <- VinsResponse (voice_response.output_speech.text)
     * </pre>
     *
     * @param oggOpus complete Ogg/Opus file (48 kHz mono recommended)
     */
    public Answer askVoice(byte[] oggOpus) throws IOException {
        return voiceTurn(oggOpus, true);
    }

    /** Recognition only: same voice request, but returns as soon as the final ASR result arrives. */
    public String transcribe(byte[] oggOpus) throws IOException {
        return voiceTurn(oggOpus, false).recognized;
    }

    private Answer voiceTurn(byte[] oggOpus, boolean needAnswer) throws IOException {
        if (ws == null) connect();
        String mid = UUID.randomUUID().toString();
        int streamId = 3;

        Map<String, Object> request = Json.obj();
        request.put("voice_session", true);
        Map<String, Object> voiceEvent = Json.obj();
        voiceEvent.put("type", "voice_input");
        request.put("event", voiceEvent);
        if (oauthToken != null) {
            Map<String, Object> opts = Json.obj();
            opts.put("oauth_token", oauthToken);
            request.put("additional_options", opts);
        }
        Map<String, Object> payload = Json.obj();
        payload.put("request", request);
        payload.put("application", applicationPayload());
        send("Vins", "VoiceInput", payload, mid, streamId);

        int step = 3200;
        for (int off = 0; off < oggOpus.length; off += step) {
            int n = Math.min(step, oggOpus.length - off);
            byte[] frame = new byte[4 + n];
            frame[0] = (byte) (streamId >>> 24);
            frame[1] = (byte) (streamId >>> 16);
            frame[2] = (byte) (streamId >>> 8);
            frame[3] = (byte) streamId;
            System.arraycopy(oggOpus, off, frame, 4, n);
            ws.sendBinary(frame);
        }
        Map<String, Object> stop = Json.obj();
        Map<String, Object> control = Json.obj();
        control.put("streamId", streamId);
        control.put("action", 0);
        control.put("reason", 0);
        control.put("messageId", mid);
        stop.put("streamcontrol", control);
        ws.sendText(Json.write(stop));

        Answer answer = new Answer();
        String partial = "";
        long deadline = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < deadline) {
            WsClient.Frame frame;
            try {
                frame = ws.readMessage();
            } catch (SocketTimeoutException e) {
                break;
            }
            if (frame.opcode == WsClient.OP_CLOSE) break;
            if (frame.opcode != WsClient.OP_TEXT) continue;
            Map<String, Object> root = Json.asMap(Json.parse(frame.text()));
            Map<String, Object> directive = Json.asMap(root == null ? null : root.get("directive"));
            if (directive == null) continue;
            Map<String, Object> header = Json.asMap(directive.get("header"));
            if (header == null) continue;
            String ref = Json.str(header.get("refMessageId"), "");
            String namespace = Json.str(header.get("namespace"), "");
            String name = Json.str(header.get("name"), "");

            if ("ASR".equals(namespace) && "Result".equals(name) && mid.equals(ref)) {
                Map<String, Object> body = Json.asMap(directive.get("payload"));
                if (body == null) continue;
                String code = Json.str(body.get("responseCode"), "");
                if ("OK".equals(code)) {
                    String text = extractAsrText(body);
                    if (text != null && !text.isEmpty()) partial = text;
                }
                if (Boolean.TRUE.equals(body.get("endOfUtt")) && !partial.isEmpty()) {
                    answer.recognized = partial;
                    if (!needAnswer) return answer;
                }
                continue;
            }

            if ("System".equals(namespace) && ("Error".equals(name) || "EventException".equals(name))) {
                throw new IOException("server error: " + Json.write(directive.get("payload")));
            }

            if ("VinsResponse".equals(name) && mid.equals(ref)) {
                Map<String, Object> body = Json.asMap(directive.get("payload"));
                Map<String, Object> response = Json.asMap(body == null ? null : body.get("response"));
                if (response == null) throw new IOException("no VinsResponse payload");
                Map<String, Object> respHeader = Json.asMap(response.get("header"));
                String sid = Json.str(respHeader == null ? null : respHeader.get("session_id"), null);
                if (sid != null && !sid.isEmpty()) sessionId = sid;
                answer.raw = response;
                answer.cards = cardTexts(response);
                answer.text = Json.str(response.get("answer"), null);
                Map<String, Object> voiceResponse = Json.asMap(body.get("voice_response"));
                Map<String, Object> outputSpeech = Json.asMap(
                        voiceResponse == null ? null : voiceResponse.get("output_speech"));
                String speech = Json.str(outputSpeech == null ? null : outputSpeech.get("text"), null);
                if (speech != null && !speech.isEmpty()) {
                    answer.text = speech;
                } else if ((answer.text == null || answer.text.isEmpty()) && !answer.cards.isEmpty()) {
                    answer.text = answer.cards.get(0);
                }
                if (answer.recognized == null) answer.recognized = partial;
                return answer;
            }
        }
        throw new IOException("timeout waiting for VinsResponse");
    }

    /** Synthesizes speech; returns Ogg/Opus bytes (48 kHz mono). */
    public byte[] tts(String text) throws IOException {
        return tts(text, DEFAULT_VOICE, "neutral");
    }

    public byte[] tts(String text, String voice, String emotion) throws IOException {
        if (ws == null) connect();
        String mid = UUID.randomUUID().toString();
        Map<String, Object> payload = Json.obj();
        payload.put("voice", voice);
        payload.put("lang", "ru-RU");
        payload.put("format", "audio/opus");
        payload.put("emotion", emotion);
        payload.put("speed", 1.0);
        payload.put("text", text);
        if (oauthToken != null) payload.put("auth_token", oauthToken);
        send("TTS", "Generate", payload, mid, -1);

        ByteArrayOutputStream audio = new ByteArrayOutputStream();
        Integer streamId = null;
        long deadline = System.currentTimeMillis() + 60000;
        while (System.currentTimeMillis() < deadline) {
            WsClient.Frame frame;
            try {
                frame = ws.readMessage();
            } catch (SocketTimeoutException e) {
                break;
            }
            if (frame.opcode == WsClient.OP_CLOSE) break;
            if (frame.opcode == WsClient.OP_TEXT) {
                Map<String, Object> root = Json.asMap(Json.parse(frame.text()));
                if (root == null) continue;
                Map<String, Object> directive = Json.asMap(root.get("directive"));
                if (directive != null) {
                    Map<String, Object> header = Json.asMap(directive.get("header"));
                    if (header != null && mid.equals(Json.str(header.get("refMessageId"), ""))) {
                        String name = Json.str(header.get("name"), "");
                        if ("Error".equals(name)) throw new IOException("tts error: " + Json.write(directive.get("payload")));
                        if ("Speak".equals(name)) {
                            Object sid = header.get("streamId");
                            if (sid instanceof Number) streamId = ((Number) sid).intValue();
                        }
                    }
                }
                Map<String, Object> control = Json.asMap(root.get("streamcontrol"));
                if (control != null) {
                    Object sid = control.get("streamId");
                    Object action = control.get("action");
                    boolean done = action instanceof Number && ((Number) action).intValue() == 0;
                    boolean same = streamId == null || (sid instanceof Number && ((Number) sid).intValue() == streamId);
                    if (done && same) break;
                }
            } else if (frame.opcode == WsClient.OP_BINARY && frame.payload.length > 4) {
                int sid = ((frame.payload[0] & 0xFF) << 24) | ((frame.payload[1] & 0xFF) << 16)
                        | ((frame.payload[2] & 0xFF) << 8) | (frame.payload[3] & 0xFF);
                if (streamId == null || sid == streamId) {
                    if (streamId == null) streamId = sid;
                    audio.write(frame.payload, 4, frame.payload.length - 4);
                }
            }
        }
        if (audio.size() == 0) throw new IOException("empty tts stream");
        return audio.toByteArray();
    }

    /**
     * Streams 16 kHz mono PCM16 to the server recognizer and returns the recognised text.
     *
     * <p>Requires an Alice-compatible OAuth token and a SpeechKit API key, exactly like the
     * client-side recognizer inside the Alice app.
     */
    public String recognize(short[] pcm, String speechKitKey) throws IOException {
        if (ws == null) connect();
        String mid = UUID.randomUUID().toString();
        int streamId = 5;

        Map<String, Object> asr = Json.obj();
        asr.put("lang", "ru-RU");
        asr.put("topic", "general");
        asr.put("application", "com.example.alisa");
        asr.put("format", "audio/x-pcm;bit=16;rate=16000");
        if (speechKitKey != null) asr.put("key", speechKitKey);
        if (oauthToken != null) asr.put("oauth_token", oauthToken);
        Map<String, Object> opts = Json.obj();
        opts.put("partial_results", true);
        opts.put("capitalize", false);
        asr.put("advancedASROptions", opts);

        Map<String, Object> payload = Json.obj();
        payload.put("asr", asr);
        send("ASR", "Recognize", payload, mid, streamId);

        byte[] bytes = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            bytes[i * 2] = (byte) (pcm[i] & 0xFF);
            bytes[i * 2 + 1] = (byte) ((pcm[i] >> 8) & 0xFF);
        }
        int step = 3200; // 100 ms of 16 kHz mono PCM16
        for (int off = 0; off < bytes.length; off += step) {
            int n = Math.min(step, bytes.length - off);
            byte[] frame = new byte[4 + n];
            frame[0] = (byte) (streamId >>> 24);
            frame[1] = (byte) (streamId >>> 16);
            frame[2] = (byte) (streamId >>> 8);
            frame[3] = (byte) streamId;
            System.arraycopy(bytes, off, frame, 4, n);
            ws.sendBinary(frame);
        }
        Map<String, Object> stop = Json.obj();
        Map<String, Object> control = Json.obj();
        control.put("streamId", streamId);
        control.put("action", 0);
        control.put("reason", 0);
        control.put("messageId", mid);
        stop.put("streamcontrol", control);
        ws.sendText(Json.write(stop));

        String text = "";
        long deadline = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < deadline) {
            WsClient.Frame frame;
            try {
                frame = ws.readMessage();
            } catch (SocketTimeoutException e) {
                break;
            }
            if (frame.opcode == WsClient.OP_CLOSE) break;
            if (frame.opcode != WsClient.OP_TEXT) continue;
            Map<String, Object> root = Json.asMap(Json.parse(frame.text()));
            Map<String, Object> directive = Json.asMap(root == null ? null : root.get("directive"));
            if (directive == null) continue;
            Map<String, Object> header = Json.asMap(directive.get("header"));
            if (header == null) continue;
            if (!"ASR".equals(Json.str(header.get("namespace"), ""))) continue;
            String name = Json.str(header.get("name"), "");
            if ("Error".equals(name) || "EventException".equals(name)) {
                throw new IOException("asr error: " + Json.write(directive.get("payload")));
            }
            if (!"Result".equals(name)) continue;
            Map<String, Object> body = Json.asMap(directive.get("payload"));
            if (body == null) continue;
            String code = Json.str(body.get("responseCode"), "");
            if (!"OK".equals(code)) throw new IOException("asr rejected: " + code);
            text = extractAsrText(body);
            Object end = body.get("endOfUtt");
            if (Boolean.TRUE.equals(end)) break;
        }
        return text;
    }

    private static String extractAsrText(Map<String, Object> body) {
        List<Object> recognition = Json.asList(body.get("recognition"));
        if (recognition == null || recognition.isEmpty()) return "";
        Map<String, Object> variant = Json.asMap(recognition.get(0));
        if (variant == null) return "";
        String normalized = Json.str(variant.get("normalized"), null);
        if (normalized != null && !normalized.isEmpty()) return normalized;
        List<Object> words = Json.asList(variant.get("words"));
        StringBuilder sb = new StringBuilder();
        if (words != null) {
            for (Object w : words) {
                Map<String, Object> word = Json.asMap(w);
                String value = Json.str(word == null ? null : word.get("value"), null);
                if (value != null) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(value);
                }
            }
        }
        return sb.toString();
    }

    /**
     * Voices an arbitrary text (not necessarily produced by Alice): splits it into speech-sized
     * chunks and synthesizes each one with Alice's TTS voice.
     */
    public java.util.List<byte[]> ttsChunks(String text, int maxChars) throws IOException {
        java.util.List<byte[]> out = new java.util.ArrayList<>();
        for (String part : splitForSpeech(text, maxChars)) {
            out.add(tts(part));
        }
        return out;
    }

    /** Splits text into chunks of at most {@code maxChars}, preferring sentence boundaries. */
    public static java.util.List<String> splitForSpeech(String text, int maxChars) {
        String clean = text
                .replaceAll("<\\[[^>]*]>", " ")
                .replaceAll("`{1,3}", "")
                .replaceAll("[*_#>]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (clean.isEmpty()) return parts;
        StringBuilder current = new StringBuilder();
        for (String sentence : clean.split("(?<=[.!?…])\\s+")) {
            if (current.length() > 0 && current.length() + sentence.length() + 1 > maxChars) {
                parts.add(current.toString().trim());
                current.setLength(0);
            }
            if (sentence.length() > maxChars) {
                // hard wrap very long sentences
                for (int i = 0; i < sentence.length(); i += maxChars) {
                    parts.add(sentence.substring(i, Math.min(sentence.length(), i + maxChars)).trim());
                }
                continue;
            }
            if (current.length() > 0) current.append(' ');
            current.append(sentence);
        }
        if (current.length() > 0) parts.add(current.toString().trim());
        return parts;
    }

    private void send(String namespace, String name, Map<String, Object> payload, String messageId, int streamId)
            throws IOException {
        Map<String, Object> header = Json.obj();
        header.put("namespace", namespace);
        header.put("name", name);
        header.put("messageId", messageId);
        if (streamId > 0) header.put("streamId", streamId);
        Map<String, Object> event = Json.obj();
        event.put("header", header);
        event.put("payload", payload);
        Map<String, Object> root = Json.obj();
        root.put("event", event);
        ws.sendText(Json.write(root));
    }

    private Map<String, Object> applicationPayload() {
        Map<String, Object> app = Json.obj();
        app.put("app_id", "com.example.alisa");
        app.put("app_version", "1.0");
        app.put("os_version", "Android");
        app.put("platform", "android");
        app.put("uuid", UUID.randomUUID().toString());
        app.put("lang", "ru-RU");
        app.put("client_time", isoNow());
        app.put("timezone", TimeZone.getDefault().getID());
        app.put("timestamp", String.valueOf(System.currentTimeMillis() / 1000L));
        return app;
    }

    private static String isoNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    @SuppressWarnings("unchecked")
    private static List<String> cardTexts(Map<String, Object> response) {
        List<String> out = new ArrayList<>();
        List<Object> cards = Json.asList(response.get("cards"));
        if (cards == null) return out;
        for (Object c : cards) {
            Map<String, Object> card = Json.asMap(c);
            String text = Json.str(card == null ? null : card.get("text"), null);
            if (text != null && !text.isEmpty()) out.add(text);
        }
        return out;
    }

    public static final class Answer {
        /** Text recognised from the Ogg/Opus utterance (voice_input only). */
        public String recognized;
        public String text;
        public List<String> cards = new ArrayList<>();
        public Map<String, Object> raw;
    }
}
