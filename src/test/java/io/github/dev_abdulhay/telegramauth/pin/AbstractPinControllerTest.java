package io.github.dev_abdulhay.telegramauth.pin;

import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AbstractPinControllerTest {

    final TokenGenerator tokens = new TokenGenerator();
    final PinService service = new PinService(new InMemoryPinStore(), new InMemoryPinDeviceStore(),
            new InMemoryPinSessionStore(), new InMemoryPinAuditLog(), (a, t, h) -> true,
            new SpringCryptoPinHasher(new BCryptPasswordEncoder(4)), new PinProperties(), tokens, Clock.systemUTC());
    final AbstractPinController controller = new AbstractPinController(service) { };

    @Test
    void statusIssuesADeviceIdWhenTheClientHasNone() {
        String sid = service.openSession(1L).sid();
        ResponseEntity<Map<String, Object>> res = controller.status(sid, null);
        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).containsEntry("status", "pin_not_set").containsKey("deviceId");
        assertThat(PinService.isValidDeviceId((String) res.getBody().get("deviceId"))).isTrue();

        assertThat(controller.status("bogus", null).getStatusCode().value()).isEqualTo(401);
    }

    @Test
    void fullScreenFlow() {
        String device = tokens.newToken();
        String sid = service.openSession(1L).sid();
        assertThat(controller.setPin(sid, device, new PinRequests.SetPin(null, "123456")).getBody())
                .containsEntry("error", "pin_weak");
        assertThat(controller.setPin(sid, device, new PinRequests.SetPin(null, "482915")).getStatusCode().value())
                .isEqualTo(200);
        assertThat(controller.status(sid, device).getBody()).containsEntry("status", "unlocked")
                .doesNotContainKey("deviceId");

        ResponseEntity<Map<String, Object>> wrong = controller.unlock(sid, device, new PinRequests.Unlock("000001"));
        assertThat(wrong.getStatusCode().value()).isEqualTo(401);
        assertThat(wrong.getBody()).containsEntry("error", "pin_wrong");

        String admin = service.openSession(2L).sid();
        controller.setPin(admin, device, new PinRequests.SetPin(null, "730264"));
        ResponseEntity<Map<String, Object>> code =
                controller.issueUnlockCode(admin, device, new PinRequests.IssueCode("730264", 1L));
        assertThat(code.getBody()).containsKey("code").containsEntry("expiresInSeconds", 900L);

        String phone = tokens.newToken();
        String fresh = service.openSession(1L).sid();
        assertThat(controller.redeemUnlockCode(fresh, phone,
                new PinRequests.Redeem((String) code.getBody().get("code"), "591736")).getStatusCode().value())
                .isEqualTo(200);
        assertThat(controller.logout(fresh).getStatusCode().value()).isEqualTo(200);
        assertThat(controller.status(fresh, phone).getStatusCode().value()).isEqualTo(401);
    }
}
