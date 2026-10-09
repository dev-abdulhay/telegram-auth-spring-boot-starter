package io.github.dev_abdulhay.telegramauth.miniapp;

/**
 * A validated contact from {@code Telegram.WebApp.requestContact}.
 *
 * @param phone normalised, without a leading {@code +}
 */
public record MiniAppContact(long userId, String phone, String firstName, String lastName) {
}
