package dev.wristai.core.alice;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Yandex Passport sign-in that yields an OAuth token without registering an OAuth app.
 *
 * <p>Flow (mirrors the Alice app's Passport "sloth/pwl" WebView login):
 * <ol>
 *   <li>GET passport.yandex.ru/pwl-yandex, remember CSRF token and cookies;</li>
 *   <li>POST auth/password/submit -> track_id;</li>
 *   <li>POST auth/magic/code -> one-time confirmation link (opened on the phone);</li>
 *   <li>poll auth/magic/code/status until the user confirms;</li>
 *   <li>POST sessions/get_session -> session cookies;</li>
 *   <li>exchange the session cookie for an OAuth token at
 *       mobileproxy.passport.yandex.net/1/bundle/oauth/token_by_sessionid.</li>
 * </ol>
 */
public final class PassportLogin {

    private static final String PASSPORT = "https://passport.yandex.ru";
    private static final String API = PASSPORT + "/pwl-yandex/api/passport/";
    private static final String MOBILE = "https://mobileproxy.passport.yandex.net";
    private static final String CLIENT_ID = "c0ebe342af7d48fbbbfcf2d2eedb8f9e";
    private static final String CLIENT_SECRET = "ad0a908f0aa341a182a37ecd75bc319e";

    private final Map<String, String> cookies = new LinkedHashMap<>();
    private final String userAgent;
    private String csrf;
    private String trackId;
    private Map<String, Object> track;
    private String lastState = "?";

    /** Last state reported by passport auth/magic/code/status (diagnostics only). */
    public String lastState() {
        return lastState;
    }

    public PassportLogin(String userAgent) {
        this.userAgent = userAgent;
    }

    public String start() throws IOException {
        String page = get(PASSPORT + "/pwl-yandex", false);
        Matcher m = Pattern.compile("__CSRF__\\s*=\\s*\"([^\"\\r\\n]+)").matcher(page);
        if (!m.find()) throw new IOException("csrf not found");
        csrf = m.group(1);

        Map<String, Object> body = Json.obj();
        body.put("retpath", PASSPORT + "/");
        Map<String, Object> track = Json.asMap(Json.parse(
                postJson(API + "auth/password/submit", Json.write(body))));
        Object tid = track == null ? null : track.get("track_id");
        if (!(tid instanceof String) || ((String) tid).isEmpty()) throw new IOException("no track_id");
        trackId = (String) tid;
        this.track = track;

        Map<String, String> form = new LinkedHashMap<>();
        form.put("location_id", "0");
        form.put("magic_track_id", trackId);
        form.put("track_id", "");
        Map<String, Object> magic = Json.asMap(Json.parse(postForm(API + "auth/magic/code", form)));
        Object link = magic == null ? null : magic.get("link");
        if (!(link instanceof String)) throw new IOException("no confirmation link");
        return (String) link;
    }

    /** Returns null while the user has not confirmed yet. */
    public String poll() throws IOException {
        if (track == null) throw new IllegalStateException("start() first");
        // Passport validates csrf_token inside the track object: send it as received.
        Map<String, Object> body = Json.obj();
        body.putAll(track);
        Map<String, Object> status = Json.asMap(Json.parse(
                postJson(API + "auth/magic/code/status", Json.write(body))));
        if (status == null) return null;
        String state = Json.str(status.get("state"), "");
        lastState = state + (Json.str(status.get("error"), "") == null ? "" : "/" + Json.str(status.get("error"), ""));
        if (!"otp_auth_finished".equals(state)) return null;
        String confirmed = Json.str(status.get("trackId"), null);
        if (confirmed == null) throw new IOException("no confirmed trackId");

        Map<String, String> form = new LinkedHashMap<>();
        form.put("track_id", confirmed);
        postForm(API + "sessions/get_session", form);

        StringBuilder cookie = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            String domain = e.getKey();
            int at = domain.indexOf('|');
            String host = at > 0 ? domain.substring(0, at) : domain;
            String name = at > 0 ? domain.substring(at + 1) : domain;
            if (host.replaceFirst("^\\.", "").equals("yandex.ru") || host.endsWith("passport.yandex.ru")) {
                if (cookie.length() > 0) cookie.append("; ");
                cookie.append(name).append('=').append(e.getValue());
            }
        }
        if (cookie.length() == 0) throw new IOException("no session cookie");

        Map<String, String> tokenForm = new LinkedHashMap<>();
        tokenForm.put("client_id", CLIENT_ID);
        tokenForm.put("client_secret", CLIENT_SECRET);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Ya-Client-Host", "passport.yandex.ru");
        headers.put("Ya-Client-Cookie", cookie.toString());
        Map<String, Object> tokenResponse = Json.asMap(Json.parse(
                postForm(MOBILE + "/1/bundle/oauth/token_by_sessionid", tokenForm, headers)));
        Object token = tokenResponse == null ? null : tokenResponse.get("access_token");
        if (!(token instanceof String)) throw new IOException("no access_token");
        return (String) token;
    }

    public Map<String, Object> accountInfo(String token) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "OAuth " + token);
        return Json.asMap(Json.parse(get(MOBILE + "/1/bundle/account/short_info/?avatar_size=islands-300", headers)));
    }

    // ---------------------------------------------------------------- HTTP

    private String get(String url, boolean unused) throws IOException {
        return request(url, "GET", null, null, null);
    }

    private String get(String url, Map<String, String> headers) throws IOException {
        return request(url, "GET", null, null, headers);
    }

    private String postJson(String url, String json) throws IOException {
        return request(url, "POST", json, "application/json", null);
    }

    private String postForm(String url, Map<String, String> form) throws IOException {
        return postForm(url, form, null);
    }

    private String postForm(String url, Map<String, String> form, Map<String, String> headers) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
              .append(URLEncoder.encode(e.getValue(), "UTF-8"));
        }
        return request(url, "POST", sb.toString(), "application/x-www-form-urlencoded", headers);
    }

    private String request(String url, String method, String body, String contentType,
                           Map<String, String> extraHeaders) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", userAgent);
        c.setRequestProperty("Accept", "application/json");
        if (csrf != null && url.startsWith(PASSPORT)) c.setRequestProperty("X-CSRF-Token", csrf);
        if (contentType != null) c.setRequestProperty("Content-Type", contentType);
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        if (cookies.size() > 0) c.setRequestProperty("Cookie", cookieHeader(url));
        if (body != null) {
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.close();
        }
        int code = c.getResponseCode();
        storeCookies(c);
        if (code >= 400) throw new IOException("http " + code);
        InputStream is = c.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = is.read(tmp)) > 0) buf.write(tmp, 0, n);
        is.close();
        return buf.toString("UTF-8");
    }

    private String cookieHeader(String url) {
        String host = url.replaceFirst("^https?://", "").split("/")[0];
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            int at = e.getKey().indexOf('|');
            String domain = at > 0 ? e.getKey().substring(0, at) : e.getKey();
            String name = at > 0 ? e.getKey().substring(at + 1) : e.getKey();
            String d = domain.replaceFirst("^\\.", "");
            if (host.equals(d) || host.endsWith("." + d)) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(name).append('=').append(e.getValue());
            }
        }
        return sb.toString();
    }

    private void storeCookies(HttpURLConnection c) {
        Map<String, List<String>> fields = c.getHeaderFields();
        List<String> setCookies = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : fields.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie")) setCookies.addAll(e.getValue());
        }
        for (String raw : setCookies) {
            String[] parts = raw.split(";");
            if (parts.length == 0) continue;
            int eq = parts[0].indexOf('=');
            if (eq <= 0) continue;
            String name = parts[0].substring(0, eq).trim();
            String value = parts[0].substring(eq + 1).trim();
            String domain = c.getURL().getHost();
            for (int i = 1; i < parts.length; i++) {
                String p = parts[i].trim();
                if (p.toLowerCase().startsWith("domain=")) domain = p.substring(7);
            }
            cookies.put(domain + "|" + name, value);
        }
    }

    /** Convenience: SHA-256 of a short string, used only for local diagnostics. */
    static String digest(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
