package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppMeResponse(long telegramId, boolean hasPhone, String phone) {
}
