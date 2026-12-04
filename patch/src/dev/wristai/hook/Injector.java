package dev.wristai.hook;

/** Loaded at runtime from wristai_hook.dex; performs the AI Voice injection. */
public final class Injector {
    public static String inject(String asr, String text) {
        try {
            Class<?> target;
            try {
                target = Class.forName("oae");
            } catch (Throwable t) {
                target = Class.forName("Loae");
            }
            target.getMethod("a", String.class, String.class).invoke(null, asr, text);
            return "ok";
        } catch (Throwable t) {
            return "err " + t;
        }
    }
}
