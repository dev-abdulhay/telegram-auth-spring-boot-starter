package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession.Status;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.ConfirmCode;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppClaimEndpointTest {

    private static final long USER = 42L;

    private static DefaultAuthFlow.Options.Builder opts(CodeConfirmation mode) {
        return DefaultAuthFlow.Options.builder().codeConfirmation(mode);
    }

    private static MvcResult claim(MiniAppHarness h, long userId, String token) throws Exception {
        return h.mvc.perform(post("/api/shop/miniapp/claim")
                .header("Authorization", tma(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("token", token)))).andReturn();
    }

    private static MvcResult confirm(MiniAppHarness h, long userId, String token, Integer code) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("token", token);
        req.put("code", code);
        return h.mvc.perform(post("/api/shop/miniapp/claim/confirm")
                .header("Authorization", tma(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req))).andReturn();
    }

    private static Status statusOf(Object entity) {
        return ((BaseAuthSession) entity).getStatus();
    }

    private static int codeOf(MiniAppHarness h, String raw) {
        return ConfirmCode.of(h.sessions.hash(raw));
    }

    @Test
    void withoutACodeStepTheClaimApprovesTheBrowserSessionWithItsHostRef() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        var created = h.sessions.create("1.2.3.4", "BrowserUA", "cart:7");
        List<AuthEvent> events = new ArrayList<>();
        h.module.getBus().subscribe(h.sessions.hash(created.rawToken()), events::add);

        MvcResult r = claim(h, USER, created.rawToken());

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("APPROVED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
        assertThat(events).singleElement().satisfies(ev -> {
            assertThat(ev.type()).isEqualTo(AuthEvent.Type.APPROVED);
            assertThat(ev.payload()).containsEntry("tgId", USER); // what the browser poll receives
        });
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP_CLAIM);
            assertThat(ctx.getHostRef()).isEqualTo("cart:7");
            assertThat(ctx.getIpAddress()).isEqualTo("1.2.3.4");
        });

        assertThat(claim(h, USER, created.rawToken()).getResponse().getStatus()).isEqualTo(410);
    }

    @Test
    void buttonModeMovesTheSessionToAwaitingCodeAndOffersChoices() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).codeButtons(4).build());
        var created = h.sessions.create("1.2.3.4", "BrowserUA");
        List<AuthEvent> events = new ArrayList<>();
        h.module.getBus().subscribe(h.sessions.hash(created.rawToken()), events::add);

        MvcResult r = claim(h, USER, created.rawToken());

        JsonNode b = body(r);
        assertThat(b.get("status").asText()).isEqualTo("AWAITING_CODE");
        List<Integer> choices = new ArrayList<>();
        b.get("choices").forEach(n -> choices.add(n.asInt()));
        assertThat(choices).hasSize(4).contains(codeOf(h, created.rawToken()));
        assertThat(b.get("ip").asText()).isEqualTo("1.2.3.4");
        assertThat(b.get("userAgent").asText()).isEqualTo("BrowserUA");
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);
        assertThat(events).extracting(AuthEvent::type).containsExactly(AuthEvent.Type.AWAITING_CODE); // poll → 202
        assertThat(h.approved).isEmpty();
    }

    @Test
    void typedModeOffersNoChoices() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.TYPED).build());
        var created = h.sessions.create("ip", "ua");
        JsonNode b = body(claim(h, USER, created.rawToken()));
        assertThat(b.get("status").asText()).isEqualTo("AWAITING_CODE");
        assertThat(b.get("choices")).isEmpty();
    }

    @Test
    void theRightCodeApproves() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua", "cart:9");
        claim(h, USER, created.rawToken());

        MvcResult r = confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken()));

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("APPROVED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP_CLAIM);
            assertThat(ctx.getHostRef()).isEqualTo("cart:9");
        });
        assertThat(confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
    }

    @Test
    void wrongCodesBurnAttemptsThenRejectAndCoolTheUserDown() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).maxCodeAttempts(2).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        int wrong = (codeOf(h, created.rawToken()) + 1) % 100;

        MvcResult first = confirm(h, USER, created.rawToken(), wrong);
        assertThat(first.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(first).get("attemptsLeft").asInt()).isEqualTo(1);

        MvcResult second = confirm(h, USER, created.rawToken(), wrong);
        assertThat(second.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(second).get("status").asText()).isEqualTo("REJECTED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.REJECTED);

        assertThat(confirm(h, USER, created.rawToken(), wrong).getResponse().getStatus()).isEqualTo(410);

        var next = h.sessions.create("ip", "ua");
        MvcResult cooled = claim(h, USER, next.rawToken());
        assertThat(cooled.getResponse().getStatus()).isEqualTo(429);
        assertThat(body(cooled).get("status").asText()).isEqualTo("COOLDOWN");
        assertThat(statusOf(next.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void aConfirmFromAnotherAccountOrForAForgottenClaimIsGone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());

        assertThat(confirm(h, 77L, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);

        // a session moved to AWAITING_CODE by the bot, never claimed here
        var botSide = h.sessions.create("ip", "ua");
        h.sessions.awaitCode(h.sessions.hash(botSide.rawToken()));
        assertThat(confirm(h, USER, botSide.rawToken(), codeOf(h, botSide.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
    }

    @Test
    void requireContactWithoutAPhoneIsAConflictAndLeavesTheSessionPending() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).requireContact(true).build());
        var created = h.sessions.create("ip", "ua");
        MvcResult r = claim(h, USER, created.rawToken());
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(r).get("status").asText()).isEqualTo("PHONE_REQUIRED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void unknownExpiredOrForeignBotSessionsAreGone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        assertThat(claim(h, USER, "no-such-token").getResponse().getStatus()).isEqualTo(410);

        var expired = h.sessions.create("ip", "ua");
        ((BaseAuthSession) expired.entity()).setExpiresAt(OffsetDateTime.now().minusMinutes(1));
        assertThat(claim(h, USER, expired.rawToken()).getResponse().getStatus()).isEqualTo(410);

        var foreign = h.sessions.create("ip", "ua");
        ((DemoSession) foreign.entity()).setBotUserId(555L);
        assertThat(claim(h, USER, foreign.rawToken()).getResponse().getStatus()).isEqualTo(410);
        assertThat(statusOf(foreign.entity())).isEqualTo(Status.PENDING);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void blockedUsersAndThrowingHandlers() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        h.user(USER, null, BaseTelegramUser.Status.BLOCKED);
        var created = h.sessions.create("ip", "ua");
        assertThat(claim(h, USER, created.rawToken()).getResponse().getStatus()).isEqualTo(403);

        h.handlerThrows = true;
        var other = h.sessions.create("ip", "ua");
        MvcResult r = claim(h, 43L, other.rawToken());
        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(statusOf(other.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void aMissingCodeIsABadRequest() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        assertThat(confirm(h, USER, created.rawToken(), null).getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void aForeignBotSessionAlreadyAwaitingCodeCannotBeConfirmedThroughThisBot() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        ((BaseAuthSession) created.entity()).setBotUserId(555L);

        assertThat(confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void aThrowingHandlerOnConfirmIsBadGatewayAndNeverApproves() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        h.handlerThrows = true;

        MvcResult r = confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken()));

        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);
    }
}
