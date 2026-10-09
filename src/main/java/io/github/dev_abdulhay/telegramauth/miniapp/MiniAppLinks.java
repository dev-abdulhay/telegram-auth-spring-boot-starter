package io.github.dev_abdulhay.telegramauth.miniapp;

/** Builds {@code t.me} links that open a Mini App with a start parameter. */
public final class MiniAppLinks {

    /** Telegram's limit for the {@code startapp} parameter. */
    public static final int MAX_START_PARAM = 512;

    private MiniAppLinks() {
    }

    /**
     * @param ref the {@code startapp} value — {@code [A-Za-z0-9_-]}, 1..512 characters
     * @throws IllegalArgumentException when any argument is blank or {@code ref}
     *         breaks the alphabet or length limit
     */
    public static String startAppLink(String botUsername, String appName, String ref) {
        if (botUsername == null || botUsername.isBlank()) {
            throw new IllegalArgumentException("botUsername must not be blank");
        }
        if (appName == null || appName.isBlank()) {
            throw new IllegalArgumentException("appName must not be blank");
        }
        if (ref == null || ref.isEmpty() || ref.length() > MAX_START_PARAM) {
            throw new IllegalArgumentException("startapp parameter must be 1.." + MAX_START_PARAM + " characters");
        }
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!allowed) {
                throw new IllegalArgumentException("startapp parameter may only contain A-Z, a-z, 0-9, _ and -");
            }
        }
        return "https://t.me/" + botUsername + "/" + appName + "?startapp=" + ref;
    }
}
