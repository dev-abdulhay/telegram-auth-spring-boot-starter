package io.github.dev_abdulhay.telegramauth.miniapp.dto;

/** @param token the raw session token — the Mini App's {@code start_param} */
public record MiniAppClaimRequest(String token) {
}
