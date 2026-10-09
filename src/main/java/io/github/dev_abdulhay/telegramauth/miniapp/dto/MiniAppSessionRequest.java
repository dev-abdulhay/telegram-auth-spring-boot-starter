package io.github.dev_abdulhay.telegramauth.miniapp.dto;

/** @param botId white-label tenant bot id; omit for the controller's own bot */
public record MiniAppSessionRequest(String initData, Long botId) {
}
