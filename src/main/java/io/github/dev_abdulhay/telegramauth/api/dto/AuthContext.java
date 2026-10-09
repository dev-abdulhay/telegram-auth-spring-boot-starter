package io.github.dev_abdulhay.telegramauth.api.dto;

import java.util.HashMap;
import java.util.Map;

/**
 * Mutable context object passed into the host approve handler. Carries the
 * request-side details captured at session creation — IP, user agent and the
 * host's own {@code hostRef} — the {@link AuthChannel} that produced the approval, plus a free-form attribute map a host can decorate
 * before its handler reads it.
 */
public final class AuthContext {

    private final String ipAddress;
    private final String userAgent;
    private final String hostRef;
    private final AuthChannel channel;
    private final Map<String, Object> attributes = new HashMap<>();

    public AuthContext(String ipAddress, String userAgent) {
        this(ipAddress, userAgent, null);
    }

    public AuthContext(String ipAddress, String userAgent, String hostRef) {
        this(ipAddress, userAgent, hostRef, AuthChannel.BOT);
    }

    /** @param channel entry point of this approval; {@code null} means {@link AuthChannel#BOT} */
    public AuthContext(String ipAddress, String userAgent, String hostRef, AuthChannel channel) {
        this.ipAddress = ipAddress;
        this.userAgent = userAgent;
        this.hostRef = hostRef;
        this.channel = (channel != null) ? channel : AuthChannel.BOT;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public String getHostRef() {
        return hostRef;
    }

    /** Which entry point produced this approval. Never {@code null}. */
    public AuthChannel getChannel() {
        return channel;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    public AuthContext setAttribute(String key, Object value) {
        attributes.put(key, value);
        return this;
    }
}
