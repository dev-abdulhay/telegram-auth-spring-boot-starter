package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ready-made bodies for the PIN screens. Maps no routes: the host subclasses it,
 * resolves the sid from its own token and the device id from its header or cookie,
 * and maps each method it wants, e.g.
 * <pre>{@code
 * @PostMapping("/pin/unlock")
 * ResponseEntity<Map<String, Object>> unlock(@RequestBody PinRequests.Unlock body, HttpServletRequest req) {
 *     return unlock(sid(req), req.getHeader("X-Device-Id"), body);
 * }
 * }</pre>
 * Errors come back as {@code {"error": "<code>"}} with the status of {@link PinError}.
 */
public abstract class AbstractPinController {

    protected final PinService pinService;

    protected AbstractPinController(PinService pinService) {
        this.pinService = pinService;
    }

    /**
     * Current state for the client: {@code status}, {@code knownDevice}, {@code lockedUntil}.
     * When the client sent no valid device id, the body also carries a new {@code deviceId}
     * to store and send from now on. The new id is not bound to the session here: the
     * first request that sends it does that, so a lost response costs nothing.
     */
    protected ResponseEntity<Map<String, Object>> status(String sid, String deviceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean hasDevice = PinService.isValidDeviceId(deviceId);
        if (!hasDevice) {
            body.put("deviceId", pinService.newDeviceId());
        }
        PinCheck check = pinService.check(sid, hasDevice ? deviceId : null);
        if (check.status() == PinStatus.SESSION_INVALID) {
            return error(PinError.SESSION_INVALID, null);
        }
        body.put("status", check.status().name().toLowerCase());
        body.put("knownDevice", check.knownDevice());
        if (check.lockedUntil() != null) body.put("lockedUntil", check.lockedUntil().toString());
        return ResponseEntity.ok(body);
    }

    protected ResponseEntity<Map<String, Object>> setPin(String sid, String deviceId, PinRequests.SetPin body) {
        return run(() -> pinService.setPin(sid, deviceId, body.oldPin(), body.newPin()));
    }

    protected ResponseEntity<Map<String, Object>> unlock(String sid, String deviceId, PinRequests.Unlock body) {
        return run(() -> pinService.unlock(sid, deviceId, body.pin()));
    }

    protected ResponseEntity<Map<String, Object>> redeemUnlockCode(String sid, String deviceId,
                                                                   PinRequests.Redeem body) {
        return run(() -> pinService.redeemUnlockCode(sid, deviceId, body.code(), body.newPin()));
    }

    /** Answers {@code {"code": "...", "expiresInSeconds": n}} for the admin to read out. */
    protected ResponseEntity<Map<String, Object>> issueUnlockCode(String sid, String deviceId,
                                                                  PinRequests.IssueCode body) {
        try {
            String code = pinService.issueUnlockCode(sid, deviceId, body.pin(), body.targetTelegramId());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("code", code);
            out.put("expiresInSeconds", pinService.unlockCodeTtlSeconds());
            return ResponseEntity.ok(out);
        } catch (PinException e) {
            return error(e.getError(), e.getLockedUntil());
        }
    }

    protected ResponseEntity<Map<String, Object>> logout(String sid) {
        pinService.logout(sid);
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    protected ResponseEntity<Map<String, Object>> error(PinError error, Instant lockedUntil) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error.code());
        if (lockedUntil != null) body.put("lockedUntil", lockedUntil.toString());
        return ResponseEntity.status(error.httpStatus()).body(body);
    }

    private ResponseEntity<Map<String, Object>> run(Runnable action) {
        try {
            action.run();
            return ResponseEntity.ok(Map.of("status", "ok"));
        } catch (PinException e) {
            return error(e.getError(), e.getLockedUntil());
        }
    }
}
