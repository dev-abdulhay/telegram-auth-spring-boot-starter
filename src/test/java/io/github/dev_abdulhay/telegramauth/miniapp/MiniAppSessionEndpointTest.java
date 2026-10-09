package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSessionService;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppSessionEndpointTest {

    private static DefaultAuthFlow.Options opts(boolean requireContact) {
        return DefaultAuthFlow.Options.builder().requireContact(requireContact)
                .codeConfirmation(CodeConfirmation.BUTTON).build();
    }

    private static MvcResult session(MiniAppHarness h, String initData, Long botId) throws Exception {
        Map<String, Object> req = botId == null ? Map.of("initData", initData) : Map.of("initData", initData, "botId", botId);
        return h.mvc.perform(post("/api/shop/miniapp/session")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req))).andReturn();
    }

    @Test
    void aNewUserSignsInThroughTheSameApproveHandlerWithTheMiniAppChannel() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        MvcResult r = session(h, TestInitData.initData(42L, Instant.now().getEpochSecond(), "tok_1"), null);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode b = body(r);
        assertThat(b.get("status").asText()).isEqualTo("APPROVED");
        assertThat(b.get("payload").get("tgId").asLong()).isEqualTo(42L);
        assertThat(b.get("hasPhone").asBoolean()).isFalse();
        assertThat(b.get("startParam").asText()).isEqualTo("tok_1");
        assertThat(h.users.findByTelegramId(42L)).isPresent();
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP);
            assertThat(ctx.getHostRef()).isNull();
        });
    }

    @Test
    void everyCallSignsInAgain() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        session(h, MiniAppHarness.initData(42L), null);
        session(h, MiniAppHarness.initData(42L), null);
        assertThat(h.approved).hasSize(2);
    }

    @Test
    void blockedUserIsForbidden() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.user(42L, null, BaseTelegramUser.Status.BLOCKED);
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("blocked");
        assertThat(h.approved).isEmpty();
    }

    @Test
    void requireContactWithoutAPhoneAsksForItAndDoesNotCallTheHandler() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(true));
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("PHONE_REQUIRED");
        assertThat(body(r).get("hasPhone").asBoolean()).isFalse();
        assertThat(h.approved).isEmpty();

        // the first call registered user 42; give that row a phone (a second h.user(42L, …) would duplicate it)
        h.users.findByTelegramId(42L).orElseThrow().setPhone("998901234567");
        MvcResult again = session(h, MiniAppHarness.initData(42L), null);
        assertThat(body(again).get("status").asText()).isEqualTo("APPROVED");
        assertThat(body(again).get("hasPhone").asBoolean()).isTrue();
        assertThat(h.approved).singleElement().satisfies(i -> assertThat(i.phone()).isEqualTo("998901234567"));
    }

    @Test
    void aThrowingHandlerIs502WithoutDetails() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.handlerThrows = true;
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("boom");
    }

    @Test
    void badExpiredOrForeignBotInitDataIs401() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        String good = MiniAppHarness.initData(42L);
        assertThat(session(h, good.replace("Q1", "Q2"), null).getResponse().getStatus()).isEqualTo(401);
        long twoHoursAgo = Instant.now().getEpochSecond() - 7200;
        assertThat(session(h, TestInitData.initData(42L, twoHoursAgo, null), null).getResponse().getStatus())
                .isEqualTo(401);
        assertThat(session(h, good, 777L).getResponse().getStatus()).isEqualTo(401);
        assertThat(session(h, "", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void meUsesTheRequestTtlAndReportsThePhone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.user(42L, "998901234567", BaseTelegramUser.Status.ACTIVE);
        long twoHoursAgo = Instant.now().getEpochSecond() - 7200; // beyond login-ttl, inside request-ttl
        MvcResult r = h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(42L, twoHoursAgo)))
                .andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("telegramId").asLong()).isEqualTo(42L);
        assertThat(body(r).get("hasPhone").asBoolean()).isTrue();
        assertThat(body(r).get("phone").asText()).isEqualTo("998901234567");

        MvcResult unknown = h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(43L))).andReturn();
        assertThat(body(unknown).get("hasPhone").asBoolean()).isFalse();
        assertThat(body(unknown).has("phone")).isFalse();
    }

    @Test
    void headerSchemeIsCaseInsensitiveButMissingOrMalformedHeadersAre401() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        String data = MiniAppHarness.initData(42L);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", "TMA  " + data))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", "Bearer " + data))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(42L))
                        .header(AbstractMiniAppAuthController.BOT_ID_HEADER, "not-a-number"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void theConstructorRefusesWhenTheLayerIsDisabled() {
        TelegramBotModule m = TelegramBotModule.builder(TestInitData.TOKEN, "demo_bot").bot(new RecordingBot()).build();
        DemoSessionService s = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m);
        DemoUserService u = new DemoUserService(new StubUserRepo());
        assertThatThrownBy(() -> new MiniAppHarness.TestMiniAppController(s, u, m, new TelegramMiniAppProperties()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("telegram.mini-app.enabled=true");
        assertThatThrownBy(() -> new MiniAppHarness.TestMiniAppController(s, u, m, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theConstructorInstallsTheStandaloneContactHandlerOnThePrimaryModule() {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        assertThat(h.module.getStandaloneContactHandler()).isInstanceOf(StandaloneContactHandler.class);
    }
}
