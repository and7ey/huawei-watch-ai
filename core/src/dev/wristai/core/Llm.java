package dev.wristai.core;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Answer source: DeepSeek chat completion or Alice (uniproxy). */
final class Llm {
    private static final String TAG = "WristAICore";
    private static final String URL = "https://api.deepseek.com/chat/completions";
    private static final String MODEL = "deepseek-chat";
    private static final String PROMPT =
            "Ты голосовой ассистент на умных часах. Ответь по-русски коротко: "
            + "1–3 предложения, без списков и разметки.";

    private Llm() {
    }

    static String ask(android.content.Context ctx, String question) throws Exception {
        if ("alice".equals(Prefs.llm(ctx))) {
            try {
                String reply = Alice.ask(ctx, question);
                if (!reply.isEmpty()) {
                    Log.i(TAG, "alice answer: " + reply);
                    return reply;
                }
            } catch (Exception exc) {
                Log.w(TAG, "alice failed: " + exc);
                if (Prefs.deepseek(ctx).isEmpty()) {
                    throw exc;
                }
                Log.i(TAG, "falling back to deepseek");
            }
        }
        return deepseek(ctx, question);
    }

    private static String deepseek(android.content.Context ctx, String question) throws Exception {
        String key = Prefs.deepseek(ctx);
        if (key.isEmpty()) {
            throw new IllegalStateException("не задан ключ DeepSeek: откройте WristAI и вставьте ключ");
        }
        JSONObject body = new JSONObject()
                .put("model", MODEL)
                .put("temperature", 0.3)
                .put("max_tokens", 300)
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", PROMPT))
                        .put(new JSONObject().put("role", "user").put("content", question)));

        HttpURLConnection conn = (HttpURLConnection) new URL(URL).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + key);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream();
            String text = readAll(stream);
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("deepseek http " + code + ": " + text);
            }
            JSONArray choices = new JSONObject(text).optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new IllegalStateException("deepseek: empty choices");
            }
            String answer = choices.getJSONObject(0)
                    .optJSONObject("message")
                    .optString("content", "")
                    .trim();
            Log.i(TAG, "deepseek ok chars=" + answer.length());
            return answer;
        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws Exception {
        if (stream == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
