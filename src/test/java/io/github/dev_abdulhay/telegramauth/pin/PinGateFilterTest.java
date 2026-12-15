package io.github.dev_abdulhay.telegramauth.pin;

import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PinGateFilterTest {

    TokenGenerator tokens = new TokenGenerator();
    PinService service;
    PinGateFilter filter;
    PinProperties props;
    String device = tokens.newToken();
    String sid;

    @BeforeEach
    void setUp() {
        props = new PinProperties();
        props.getFilter().setExcludePaths(List.of("/api/pin/**"));
        service = new PinService(new InMemoryPinStore(), new InMemoryPinDeviceStore(), new InMemoryPinSessionStore(),
                new InMemoryPinAuditLog(), null, new SpringCryptoPinHasher(new BCryptPasswordEncoder(4)), props,
                tokens, Clock.systemUTC());
        filter = new PinGateFilter(service, r -> r.getHeader("X-Sid"), props.getFilter());
        sid = service.openSession(1L).sid();
    }

    MockHttpServletResponse call(String path, String sidHeader, String deviceHeader) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        if (sidHeader != null) req.addHeader("X-Sid", sidHeader);
        if (deviceHeader != null) req.addHeader("X-Device-Id", deviceHeader);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void refusesUntilUnlockedThenLetsThrough() throws Exception {
        MockHttpServletResponse notSet = call("/api/orders", sid, device);
        assertThat(notSet.getStatus()).isEqualTo(409);
        assertThat(notSet.getContentAsString()).isEqualTo("{\"error\":\"pin_not_set\"}");

        service.setPin(sid, device, null, "482915");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/orders");
        req.addHeader("X-Sid", sid);
        req.setCookies(new Cookie("tg_device", device));
        MockHttpServletResponse ok = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, ok, chain);
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
        assertThat(req.getAttribute(PinGateFilter.ATTRIBUTE)).isInstanceOf(PinCheck.class);

        assertThat(call("/api/orders", sid, null).getStatus()).isEqualTo(403);
    }

    @Test
    void noSidMeansSessionInvalid() throws Exception {
        MockHttpServletResponse res = call("/api/orders", null, device);
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("session_invalid");
    }

    @Test
    void lockedAnswers423WithTheEnd() throws Exception {
        service.setPin(sid, device, null, "482915");
        String other = service.openSession(1L).sid();
        String phone = tokens.newToken();
        for (int i = 0; i < 5; i++) {
            try {
                service.unlock(other, phone, "000001");
            } catch (PinException ignored) {
                // counting up to the lock
            }
        }
        MockHttpServletResponse res = call("/api/orders", other, phone);
        assertThat(res.getStatus()).isEqualTo(423);
        assertThat(res.getContentAsString()).contains("pin_locked").contains("lockedUntil");
    }

    @Test
    void encodedOrDecoratedPathsAreStillGuarded() throws Exception {
        for (String path : List.of("/%61pi/orders", "/api;x=1/orders", "//api/orders", "/api/%2e/orders")) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
            req.setRequestURI(path);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).as(path).isEqualTo(401);
        }
    }

    @Test
    void unguardedAndExcludedPathsPass() throws Exception {
        assertThat(call("/public/info", null, null).getStatus()).isEqualTo(200);
        assertThat(call("/api/pin/unlock", null, null).getStatus()).isEqualTo(200);
    }

    @Test
    void corsPreflightPassesWithoutASid() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("OPTIONS", "/api/orders");
        req.addHeader("Origin", "https://app.example");
        req.addHeader("Access-Control-Request-Method", "POST");
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void plainOptionsIsStillGuarded() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("OPTIONS", "/api/orders");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(401);
    }
}
