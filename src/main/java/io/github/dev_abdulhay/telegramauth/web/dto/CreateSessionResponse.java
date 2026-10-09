package io.github.dev_abdulhay.telegramauth.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * @param miniAppLink {@code https://t.me/<bot>/<app>?startapp=<token>} when the
 *                    Mini App layer is enabled and {@code app-name} is set;
 *                    otherwise {@code null} and omitted from the JSON
 */
public record CreateSessionResponse(
        String token,
        String botDeepLink,
        OffsetDateTime expiresAt,
        List<String> transports,
        @JsonInclude(JsonInclude.Include.NON_NULL) String miniAppLink
) {
    /** Pre-0.6.0 shape, without a Mini App link. */
    public CreateSessionResponse(String token, String botDeepLink, OffsetDateTime expiresAt, List<String> transports) {
        this(token, botDeepLink, expiresAt, transports, null);
    }
}
