package io.github.dev_abdulhay.telegramauth.miniapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.request.async.WebAsyncUtils;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppPhoneEndpointTest {

    private static final long USER = 42L;

    private static MiniAppHarness harness() {
        MiniAppHarness h = new MiniAppHarness(DefaultAuthFlow.Options.builder()
                .codeConfirmation(CodeConfirmation.OFF).build());
        h.user(USER, null, BaseTelegramUser.Status.ACTIVE);
        return h;
    }

    private static MiniAppHarness blockedHarness() {
        MiniAppHarness h = new MiniAppHarness(DefaultAuthFlow.Options.builder()
                .codeConfirmation(CodeConfirmation.OFF).build());
        h.user(USER, null, BaseTelegramUser.Status.BLOCKED);
        return h;
    }

    private static MvcResult postPhone(MiniAppHarness h, String contact) throws Exception {
        return h.mvc.perform(post("/api/shop/miniapp/phone")
                .header("Authorization", tma(USER))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("contact", contact)))).andReturn();
    }

    private static MvcResult startWait(MiniAppHarness h, String timeout) throws Exception {
        return h.mvc.perform(get("/api/shop/miniapp/phone/wait").param("timeout", timeout)
                .header("Authorization", tma(USER))).andReturn();
    }

    /** MockMvc has no container timer; fire the servlet async timeout by hand. */
    private static void fireTimeout(MvcResult r) throws Exception {
        MockAsyncContext ctx = (MockAsyncContext) r.getRequest().getAsyncContext();
        for (AsyncListener l : ctx.getListeners()) {
            l.onTimeout(new AsyncEvent(ctx));
        }
    }

    /** A genuinely open wait: async started with no result yet (a 429 also starts async, but is already resolved). */
    private static void assertOpenWait(MvcResult r) {
        assertThat(r.getRequest().isAsyncStarted()).isTrue();
        assertThat(WebAsyncUtils.getAsyncManager(r.getRequest()).hasConcurrentResult()).isFalse();
    }

    private static JsonNode dispatched(MiniAppHarness h, MvcResult async) throws Exception {
        return body(h.mvc.perform(asyncDispatch(async)).andReturn());
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    @Test
    void aSignedContactStoresThePhone() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(USER, "+998901234567", now()));
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("hasPhone").asBoolean()).isTrue();
        assertThat(body(r).get("phone").asText()).isEqualTo("998901234567");
        assertThat(h.users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("998901234567");
    }

    @Test
    void someoneElsesContactIs403() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(99L, "+998901234567", now()));
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("contact_not_own");
        assertThat(h.users.findByTelegramId(USER).orElseThrow().getPhone()).isNull();
    }

    @Test
    void aContactSignedWithAnotherTokenIs401() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(USER, "+998901234567", now(), "999:OTHER"));
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void waitReturnsAtOnceWhenThePhoneIsAlreadyKnown() throws Exception {
        MiniAppHarness h = harness();
        // update the harness's user in place: the stub repo would happily hold a second row for USER
        h.users.findByTelegramId(USER).orElseThrow().setPhone("998901234567");
        MvcResult r = startWait(h, "5");
        JsonNode b = dispatched(h, r);
        assertThat(b.get("hasPhone").asBoolean()).isTrue();
        assertThat(b.get("phone").asText()).isEqualTo("998901234567");
    }

    @Test
    void aContactSentToTheBotWhileWaitingReleasesTheWait() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "5");
        assertThat(r.getRequest().isAsyncStarted()).isTrue();

        JsonNode update = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(Map.of("message", Map.of(
                "chat", Map.of("id", USER, "type", "private"),
                "from", Map.of("id", USER, "first_name", "Ali", "language_code", "uz"),
                "contact", Map.of("user_id", USER, "phone_number", "+998901234567")))));
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        try {
            ex.schedule(() -> h.module.getStandaloneContactHandler().accept(update), 300, TimeUnit.MILLISECONDS);
            JsonNode b = dispatched(h, r);
            assertThat(b.get("hasPhone").asBoolean()).isTrue();
            assertThat(b.get("phone").asText()).isEqualTo("998901234567");
        } finally {
            ex.shutdownNow();
            assertThat(ex.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void aPhonePostedFromTheMiniAppAlsoReleasesAPendingWait() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "5");
        postPhone(h, TestInitData.contact(USER, "+998901234567", now()));
        assertThat(dispatched(h, r).get("hasPhone").asBoolean()).isTrue();
    }

    @Test
    void timeoutAnswersHasPhoneFalse() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "1");
        fireTimeout(r);
        JsonNode b = dispatched(h, r);
        assertThat(b.get("hasPhone").asBoolean()).isFalse();
        assertThat(b.has("phone")).isFalse();
    }

    @Test
    void theFourthConcurrentWaitIs429AndAFinishedWaitFreesItsSlot() throws Exception {
        MiniAppHarness h = harness();
        MvcResult first = startWait(h, "5");
        startWait(h, "5");
        startWait(h, "5");
        MvcResult fourth = startWait(h, "5");
        assertThat(h.mvc.perform(asyncDispatch(fourth)).andReturn().getResponse().getStatus()).isEqualTo(429);

        fireTimeout(first);
        MvcResult again = startWait(h, "5");
        assertOpenWait(again);
    }

    @Test
    void aWaitEndedByAPhoneLinkedEventFreesItsSlot() throws Exception {
        MiniAppHarness h = harness();
        MvcResult[] open = {startWait(h, "5"), startWait(h, "5"), startWait(h, "5")};
        // the event alone ends the waits: nothing is stored, so a new wait cannot short-circuit from the DB
        h.module.getBus().publish("phone:123:" + USER, AuthEvent.phoneLinked("998901234567"));
        for (MvcResult r : open) {
            assertThat(dispatched(h, r).get("hasPhone").asBoolean()).isTrue();
        }
        MvcResult[] next = {startWait(h, "5"), startWait(h, "5"), startWait(h, "5"), startWait(h, "5")};
        for (int i = 0; i < 3; i++) {
            assertOpenWait(next[i]);
        }
        assertThat(h.mvc.perform(asyncDispatch(next[3])).andReturn().getResponse().getStatus()).isEqualTo(429);
    }

    @Test
    void aBlockedUserIs403OnPhone() throws Exception {
        MiniAppHarness h = blockedHarness();
        MvcResult r = postPhone(h, TestInitData.contact(USER, "+998901234567", now()));
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("blocked");
        assertThat(h.users.findByTelegramId(USER).orElseThrow().getPhone()).isNull();
    }

    @Test
    void aBlockedUserIs403OnWait() throws Exception {
        MiniAppHarness h = blockedHarness();
        MvcResult r = startWait(h, "5");
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("blocked");
    }

    @Test
    void aBlockedUserIs403OnMe() throws Exception {
        MiniAppHarness h = blockedHarness();
        MvcResult r = h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(USER))).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("blocked");
    }

    @Test
    void timeoutIsClampedToTheConfiguredMaximum() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "999");
        assertThat(r.getRequest().getAsyncContext().getTimeout())
                .isEqualTo(h.props.getPhoneWaitMaxTimeout().toMillis());
    }

    @Test
    void aHugeTimeoutCannotOverflowIntoAnUnboundedWait() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, String.valueOf(Long.MAX_VALUE));
        assertThat(r.getRequest().getAsyncContext().getTimeout())
                .isEqualTo(h.props.getPhoneWaitMaxTimeout().toMillis());
        MvcResult small = startWait(h, String.valueOf(Long.MIN_VALUE));
        assertThat(small.getRequest().getAsyncContext().getTimeout()).isEqualTo(1000L);
    }
}
