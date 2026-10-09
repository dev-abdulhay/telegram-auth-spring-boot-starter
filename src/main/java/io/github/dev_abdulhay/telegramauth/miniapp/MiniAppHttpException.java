package io.github.dev_abdulhay.telegramauth.miniapp;

import org.springframework.http.HttpStatus;

import java.util.Map;

/** A Mini App answer other than 200/401: status plus a small JSON body with no internals. */
public final class MiniAppHttpException extends RuntimeException {

    private final HttpStatus status;
    private final Map<String, Object> body;

    public MiniAppHttpException(HttpStatus status, Map<String, Object> body) {
        super(status.toString(), null, false, false);
        this.status = status;
        this.body = body;
    }

    public HttpStatus getStatus() { return status; }
    public Map<String, Object> getBody() { return body; }
}
