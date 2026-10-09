package io.github.dev_abdulhay.telegramauth.api.dto;

/**
 * Which entry point produced an approval, so one approve handler can tell them
 * apart when it needs to (for example to skip a cart merge on a plain Mini App
 * sign-in).
 */
public enum AuthChannel {
    /** Login confirmed inside the bot chat ({@code /start <token>}). */
    BOT,
    /** Sign-in from inside the Mini App itself ({@code POST /miniapp/session}). */
    MINI_APP,
    /** A browser session confirmed from the Mini App ({@code POST /miniapp/claim}). */
    MINI_APP_CLAIM
}
