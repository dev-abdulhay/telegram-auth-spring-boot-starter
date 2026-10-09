package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * @param status     {@code APPROVED} or {@code PHONE_REQUIRED}
 * @param payload    the approve handler's payload; absent on {@code PHONE_REQUIRED}
 * @param startParam the {@code startapp} value, as is; absent when none
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppSessionResponse(String status, Map<String, Object> payload, boolean hasPhone, String startParam) {
}
