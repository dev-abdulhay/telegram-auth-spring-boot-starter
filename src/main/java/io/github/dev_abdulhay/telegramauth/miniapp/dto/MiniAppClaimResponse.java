package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * @param status       {@code APPROVED}, {@code AWAITING_CODE}, {@code WRONG_CODE} or {@code REJECTED}
 * @param choices      numbers to offer on {@code AWAITING_CODE} and, reshuffled, on {@code WRONG_CODE}
 *                     ({@code BUTTON}); empty for {@code TYPED}
 * @param ip           the browser session's IP, to show on the confirmation screen
 * @param userAgent    the browser session's user agent, likewise
 * @param attemptsLeft on {@code WRONG_CODE}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppClaimResponse(String status, List<Integer> choices, String ip, String userAgent,
                                   Integer attemptsLeft) {

    public static MiniAppClaimResponse approved() {
        return new MiniAppClaimResponse("APPROVED", null, null, null, null);
    }

    public static MiniAppClaimResponse awaitingCode(List<Integer> choices, String ip, String userAgent) {
        return new MiniAppClaimResponse("AWAITING_CODE", choices, ip, userAgent, null);
    }

    public static MiniAppClaimResponse wrongCode(int attemptsLeft, List<Integer> choices) {
        return new MiniAppClaimResponse("WRONG_CODE", choices, null, null, attemptsLeft);
    }

    public static MiniAppClaimResponse rejected() {
        return new MiniAppClaimResponse("REJECTED", null, null, null, null);
    }
}
