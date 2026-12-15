package io.github.dev_abdulhay.telegramauth.pin;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** The README's PIN controller, kept compiling (not registered: no {@code @RestController}). */
class ReadmePinControllerShape extends AbstractPinController {

    ReadmePinControllerShape(PinService pins) {
        super(pins);
    }

    @GetMapping("/status")
    ResponseEntity<Map<String, Object>> status(HttpServletRequest req) {
        return status(sid(req), req.getHeader("X-Device-Id"));
    }

    @PostMapping("/set")
    ResponseEntity<Map<String, Object>> set(@RequestBody PinRequests.SetPin body, HttpServletRequest req) {
        return setPin(sid(req), req.getHeader("X-Device-Id"), body);
    }

    @PostMapping("/unlock")
    ResponseEntity<Map<String, Object>> unlock(@RequestBody PinRequests.Unlock body, HttpServletRequest req) {
        return unlock(sid(req), req.getHeader("X-Device-Id"), body);
    }

    @PostMapping("/redeem")
    ResponseEntity<Map<String, Object>> redeem(@RequestBody PinRequests.Redeem body, HttpServletRequest req) {
        return redeemUnlockCode(sid(req), req.getHeader("X-Device-Id"), body);
    }

    @PostMapping("/unlock-codes")
    ResponseEntity<Map<String, Object>> issue(@RequestBody PinRequests.IssueCode body, HttpServletRequest req) {
        return issueUnlockCode(sid(req), req.getHeader("X-Device-Id"), body);
    }

    @PostMapping("/logout")
    ResponseEntity<Map<String, Object>> logout(HttpServletRequest req) {
        return logout(sid(req));
    }

    private String sid(HttpServletRequest req) {
        return req.getHeader("Authorization");
    }
}
