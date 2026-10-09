package io.github.dev_abdulhay.telegramauth.web;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Client IP for auditing and rate limiting, honouring {@code X-Forwarded-For}
 * only when the module opted in. See
 * {@link AbstractTelegramAuthController#forwardedFor(String, int)} for how
 * trusted hops are counted.
 */
public final class ClientIps {

    private ClientIps() {
    }

    public static String of(HttpServletRequest req, TelegramBotModule module) {
        if (module.isTrustProxyHeaders()) {
            String ip = AbstractTelegramAuthController.forwardedFor(
                    req.getHeader("X-Forwarded-For"), module.getTrustedProxyHops());
            if (ip != null) return ip;
        }
        return req.getRemoteAddr();
    }
}
