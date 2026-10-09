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
import ch.qos.logback.classic.Level;
import io.github.dev_abdulhay.telegramauth.service.AbstractSessionService;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.time.Duration;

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

    /** Runs {@code body} with the session service's expected "handler threw" stack traces muted. */
    private static void quietly(ThrowingRunnable body) throws Exception {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AbstractSessionService.class);
        Level before = logger.getLevel();
        logger.setLevel(Level.OFF);
        try {
            body.run();
        } finally {
            logger.setLevel(before);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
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
        assertThat(body(first).get("choices")).hasSize(3); // reshuffled, like the bot's retry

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
        MvcResult[] out = new MvcResult[1];
        quietly(() -> out[0] = claim(h, 43L, other.rawToken()));
        MvcResult r = out[0];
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

        MvcResult[] out = new MvcResult[1];
        quietly(() -> out[0] = confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken())));
        MvcResult r = out[0];

        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);
    }

    @Test
    void aBlockedUserConfirmingEndsTheBrowserSession() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        h.users.findByTelegramId(USER).orElseThrow().setStatus(BaseTelegramUser.Status.BLOCKED);

        assertThat(confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(403);
        assertThat(statusOf(created.entity())).isEqualTo(Status.REJECTED);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void typedModeApprovesOnTheRightCode() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.TYPED).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());

        MvcResult r = confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken()));

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
    }

    @Test
    void confirmingWhileCoolingDownIsTooManyRequests() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).maxCodeAttempts(1).build());
        var first = h.sessions.create("ip", "ua");
        var second = h.sessions.create("ip", "ua");
        claim(h, USER, first.rawToken());
        claim(h, USER, second.rawToken()); // both claimed before the cooldown starts
        assertThat(confirm(h, USER, first.rawToken(), (codeOf(h, first.rawToken()) + 1) % 100)
                .getResponse().getStatus()).isEqualTo(403);

        MvcResult cooled = confirm(h, USER, second.rawToken(), codeOf(h, second.rawToken()));

        assertThat(cooled.getResponse().getStatus()).isEqualTo(429);
        assertThat(body(cooled).get("status").asText()).isEqualTo("COOLDOWN");
        assertThat(statusOf(second.entity())).isEqualTo(Status.AWAITING_CODE);
    }

    @Test
    void coolingDownBeatsMissingPhoneOnClaim() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).maxCodeAttempts(1).requireContact(true).build());
        h.user(USER, "+998901234567", BaseTelegramUser.Status.ACTIVE);
        var first = h.sessions.create("ip", "ua");
        claim(h, USER, first.rawToken());
        confirm(h, USER, first.rawToken(), (codeOf(h, first.rawToken()) + 1) % 100);
        h.user(USER, null, BaseTelegramUser.Status.ACTIVE);

        assertThat(claim(h, USER, h.sessions.create("ip", "ua").rawToken()).getResponse().getStatus()).isEqualTo(429);
    }

    @Test
    void concurrentConfirmsCannotExceedTheAttemptLimit() throws Exception {
        int buttons = 6;
        for (int round = 0; round < 25; round++) {
            MiniAppHarness h = new MiniAppHarness(
                    opts(CodeConfirmation.BUTTON).codeButtons(buttons).maxCodeAttempts(1).build());
            var created = h.sessions.create("ip", "ua");
            JsonNode offered = body(claim(h, USER, created.rawToken())).get("choices");
            List<Integer> choices = new ArrayList<>();
            offered.forEach(n -> choices.add(n.asInt()));
            assertThat(choices).hasSize(buttons);

            ExecutorService pool = Executors.newFixedThreadPool(buttons);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (int code : choices) {
                results.add(pool.submit(() -> {
                    go.await();
                    return confirm(h, USER, created.rawToken(), code).getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : results) statuses.add(f.get());
            pool.shutdown();

            // one attempt was reserved: exactly one request got past 410/429 (a late one may see the
            // fresh cooldown), and it approves only if it was the right one
            assertThat(statuses.stream().filter(s -> s != 410 && s != 429)).hasSize(1);
            assertThat(h.approved.size()).isLessThanOrEqualTo(1);
            assertThat(h.approved.size() == 1).isEqualTo(statuses.contains(200));
            assertThat(statuses.contains(403)).isEqualTo(h.approved.isEmpty());
        }
    }

    @Test
    void aWrongGuessFinishingAfterTheSessionWasApprovedIsGoneWithoutAStrike() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Runnable> duringCheck = new java.util.concurrent.atomic.AtomicReference<>();
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).maxCodeAttempts(1).build(),
                b -> b.confirmCodeGenerator(hash -> {
                    Runnable r = duringCheck.getAndSet(null);
                    if (r != null) r.run(); // a concurrent right guess approves while this one is checked
                    return ConfirmCode.of(hash);
                }));
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        String hash = h.sessions.hash(created.rawToken());
        int wrong = (codeOf(h, created.rawToken()) + 1) % 100;
        duringCheck.set(() -> h.sessions.approve(hash, h.users.findByTelegramId(USER).orElseThrow()));

        MvcResult r = confirm(h, USER, created.rawToken(), wrong);

        assertThat(r.getResponse().getStatus()).isEqualTo(410);
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
        var next = h.sessions.create("ip", "ua");
        assertThat(claim(h, USER, next.rawToken()).getResponse().getStatus()).isEqualTo(200); // no cooldown
    }

    @Test
    void codeConfirmationOffWarnsOncePerBot() throws Exception {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(AbstractMiniAppAuthController.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
            claim(h, USER, h.sessions.create("ip", "ua").rawToken());
            claim(h, USER, h.sessions.create("ip", "ua").rawToken());
            assertThat(appender.list).filteredOn(e -> e.getMessage().contains("codeConfirmation=OFF"))
                    .singleElement().satisfies(e -> assertThat(e.getLevel()).isEqualTo(Level.WARN));
        } finally {
            logger.detachAppender(appender);
        }
    }
}
