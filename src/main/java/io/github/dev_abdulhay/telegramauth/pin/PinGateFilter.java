package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Lets a request on a guarded path through only while the unlock window is open.
 * Otherwise answers with JSON {@code {"error": "<code>"}}: {@code session_invalid} 401
 * (also when the request has no sid at all, so tokens issued before the PIN was
 * enabled cannot slip past), {@code pin_required} 403, {@code pin_not_set} 409,
 * {@code pin_locked} 423 with {@code lockedUntil} when the lock is temporary.
 * The {@link PinCheck} of a passed request is stored in the {@link #ATTRIBUTE} request attribute.
 */
public class PinGateFilter extends OncePerRequestFilter {

    public static final String ATTRIBUTE = PinCheck.class.getName();

    private final PinService service;
    private final PinSidResolver sidResolver;
    private final PinProperties.Filter settings;
    private static final UrlPathHelper PATHS = new UrlPathHelper();

    private final AntPathMatcher matcher = new AntPathMatcher();

    public PinGateFilter(PinService service, PinSidResolver sidResolver, PinProperties.Filter settings) {
        this.service = service;
        this.sidResolver = sidResolver;
        this.settings = settings;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // A browser sends CORS preflights without credentials; answering them 401 breaks every
        // cross-origin call. They reach no handler, so letting them through exposes nothing.
        if (CorsUtils.isPreFlightRequest(request)) return true;
        // Decoded, without ;params, slashes collapsed: the path MVC routes on. Matching the raw
        // URI would let /%61pi/orders or /api;x/orders skip the filter yet reach /api/orders.
        String path = PATHS.getPathWithinApplication(request).replaceAll("/{2,}", "/");
        return !matchesAny(settings.getPaths(), path) || matchesAny(settings.getExcludePaths(), path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String sid = sidResolver.resolveSid(request);
        PinCheck check = sid == null ? PinCheck.invalid() : service.check(sid, deviceId(request));
        if (check.isUnlocked()) {
            request.setAttribute(ATTRIBUTE, check);
            chain.doFilter(request, response);
            return;
        }
        PinError error = switch (check.status()) {
            case PIN_REQUIRED -> PinError.PIN_REQUIRED;
            case PIN_NOT_SET -> PinError.PIN_NOT_SET;
            case LOCKED -> PinError.PIN_LOCKED;
            default -> PinError.SESSION_INVALID;
        };
        response.setStatus(error.httpStatus());
        response.setContentType("application/json");
        String body = "{\"error\":\"" + error.code() + "\""
                + (check.lockedUntil() == null ? "" : ",\"lockedUntil\":\"" + check.lockedUntil() + "\"") + "}";
        response.getWriter().write(body);
    }

    private String deviceId(HttpServletRequest request) {
        String header = request.getHeader(settings.getDeviceHeader());
        if (header != null && !header.isBlank()) return header;
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (c.getName().equals(settings.getDeviceCookie())) return c.getValue();
            }
        }
        return null;
    }

    private boolean matchesAny(List<String> patterns, String path) {
        if (patterns == null) return false;
        for (String p : patterns) {
            if (matcher.match(p, path)) return true;
        }
        return false;
    }
}
