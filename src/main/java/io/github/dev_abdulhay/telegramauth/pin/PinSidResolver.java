package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Host-side: where the sid lives in a request, typically a claim of the host's own
 * JWT. Needed by {@link PinGateFilter}, since only the host knows its token format.
 */
@FunctionalInterface
public interface PinSidResolver {

    /** The sid, or {@code null} when the request carries none (the filter then answers 401). */
    String resolveSid(HttpServletRequest request);
}
