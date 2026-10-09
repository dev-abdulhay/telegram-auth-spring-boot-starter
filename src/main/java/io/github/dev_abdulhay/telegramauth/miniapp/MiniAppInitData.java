package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;

import java.time.Instant;

/**
 * A validated {@code Telegram.WebApp.initData}. {@code user.phone()} is always
 * {@code null} — initData never carries a phone number.
 *
 * @param startParam the {@code startapp} value the Mini App was opened with, or {@code null}
 * @param queryId    Telegram's {@code query_id}, or {@code null}
 */
public record MiniAppInitData(TelegramUserInfo user, String startParam, Instant authDate, String queryId) {
}
