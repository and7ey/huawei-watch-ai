package dev.wristai.core;

import android.content.Context;
import android.util.Log;

import dev.wristai.core.alice.AliceSession;

/**
 * Thin shared wrapper around the uniproxy session.
 *
 * Anonymous Alice works without a token; if the user signed in with Yandex
 * Passport, the OAuth token is passed to both SynchronizeState and the
 * dialogue requests.
 */
final class Alice {
    private static final String TAG = "WristAICore";

    private static AliceSession session;
    private static String sessionToken;

    private Alice() {
    }

    private static synchronized AliceSession session(Context ctx) throws Exception {
        String token = Prefs.aliceToken(ctx);
        if (session != null && !token.equals(sessionToken)) {
            session.close();
            session = null;
        }
        if (session == null) {
            session = new AliceSession(AliceSession.DEFAULT_URL,
                    token.isEmpty() ? null : token);
            sessionToken = token;
            long started = System.currentTimeMillis();
            session.connect();
            session.synchronize();
            Log.i(TAG, "alice connected in " + (System.currentTimeMillis() - started)
                    + " ms, auth=" + !token.isEmpty());
        }
        return session;
    }

    static synchronized String ask(Context ctx, String text) throws Exception {
        try {
            AliceSession.Answer answer = session(ctx).ask(text, false);
            String reply = answer.text == null ? "" : answer.text.trim();
            Log.i(TAG, "alice answer chars=" + reply.length());
            return reply;
        } catch (Exception exc) {
            reset();
            throw exc;
        }
    }

    static synchronized byte[] tts(Context ctx, String text, String voice) throws Exception {
        try {
            return session(ctx).tts(text, voice, "neutral");
        } catch (Exception exc) {
            reset();
            throw exc;
        }
    }

    static synchronized void reset() {
        if (session != null) {
            try {
                session.close();
            } catch (Throwable ignored) {
            }
            session = null;
        }
    }
}
