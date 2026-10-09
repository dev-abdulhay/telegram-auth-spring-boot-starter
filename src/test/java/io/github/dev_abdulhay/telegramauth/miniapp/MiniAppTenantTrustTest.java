package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.example.demo.DemoSessionService;
import com.example.demo.DemoUser;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import io.github.dev_abdulhay.telegramauth.whitelabel.RunningBot;
import io.github.dev_abdulhay.telegramauth.whitelabel.TenantBotRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A tenant's token can sign initData for any telegramId, and users are global:
 * a tenant Mini App may create a user or fill a blank phone, never rewrite one.
 */
class MiniAppTenantTrustTest {

    private static final long USER = 42L;
    private static final long TENANT_ID = 555L;
    private static final String TENANT_TOKEN = "555:CHILD";

    @RestController
    @RequestMapping("/api/shop")
    static class TenantAwareController extends AbstractMiniAppAuthController<DemoUser, DemoSession> {
        TenantAwareController(DemoSessionService s, DemoUserService u, TelegramBotModule m,
                              TelegramMiniAppProperties p, TenantBotRegistry<DemoUser, DemoSession> t) {
            super(s, u, m, p, t);
        }
    }

    private final List<AuthContext> contexts = new CopyOnWriteArrayList<>();
    private final StubUserRepo userRepo = new StubUserRepo();
    private final DemoUserService users = new DemoUserService(userRepo);
    private final TelegramBotModule primaryModule = module(TestInitData.TOKEN, null);
    private final TelegramBotModule tenantModule = module(TENANT_TOKEN, TENANT_ID);
    private final DemoSessionService tenantSessions =
            new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), tenantModule);
    private final MockMvc mvc;

    MiniAppTenantTrustTest() {
        DefaultAuthFlow.Options off = DefaultAuthFlow.Options.builder().codeConfirmation(CodeConfirmation.OFF).build();
        DemoSessionService primarySessions =
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), primaryModule);
        new DefaultAuthFlow<>(users, primarySessions, primaryModule, off);
        new DefaultAuthFlow<>(users, tenantSessions, tenantModule, off);
        RunningBot<DemoUser, DemoSession> tenant = new RunningBot<>(tenantModule, tenantSessions);
        TenantBotRegistry<DemoUser, DemoSession> registry = new TenantBotRegistry<>(null, null, null, null, null) {
            @Override
            public Optional<RunningBot<DemoUser, DemoSession>> runningBot(long botUserId) {
                return botUserId == TENANT_ID ? Optional.of(tenant) : Optional.empty();
            }
        };
        TelegramMiniAppProperties props = new TelegramMiniAppProperties();
        props.setEnabled(true);
        mvc = MockMvcBuilders.standaloneSetup(
                new TenantAwareController(primarySessions, users, primaryModule, props, registry)).build();
    }

    private TelegramBotModule module(String token, Long botUserId) {
        return TelegramBotModule.builder(token, "bot_" + token.substring(0, token.indexOf(':')))
                .bot(new RecordingBot())
                .botUserId(botUserId)
                .approveHandler((info, ctx) -> {
                    contexts.add(ctx);
                    return new AuthApproveResult(Map.of("tgId", info.telegramId()));
                })
                .build();
    }

    private static String initData(String token) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("user", "{\"id\":" + USER + ",\"first_name\":\"Mallory\",\"last_name\":\"X\","
                + "\"username\":\"mallory\",\"language_code\":\"en\"}");
        f.put("auth_date", String.valueOf(Instant.now().getEpochSecond()));
        return TestInitData.sign(f, token);
    }

    private DemoUser existing(String phone) {
        DemoUser u = new DemoUser();
        u.setTelegramId(USER);
        u.setFirstName("Ali");
        u.setUsername("ali");
        u.setLanguageCode("uz");
        u.setPhone(phone);
        u.setStatus(BaseTelegramUser.Status.ACTIVE);
        return userRepo.save(u);
    }

    private DemoUser stored() {
        return users.findByTelegramId(USER).orElseThrow();
    }

    private MvcResult session(String token, Long botId) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("initData", initData(token));
        if (botId != null) req.put("botId", botId);
        return mvc.perform(post("/api/shop/miniapp/session")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req))).andReturn();
    }

    private MvcResult tenantPhone(String phone) throws Exception {
        return mvc.perform(post("/api/shop/miniapp/phone")
                .header("Authorization", "tma " + initData(TENANT_TOKEN))
                .header(AbstractMiniAppAuthController.BOT_ID_HEADER, String.valueOf(TENANT_ID))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("contact",
                        TestInitData.contact(USER, phone, Instant.now().getEpochSecond(), TENANT_TOKEN)))))
                .andReturn();
    }

    @Test
    void aTenantSignInNeverRewritesAnExistingUserAndTellsTheHandlerWhichBot() throws Exception {
        existing("998901112233");

        MvcResult r = session(TENANT_TOKEN, TENANT_ID);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        DemoUser u = stored();
        assertThat(u.getFirstName()).isEqualTo("Ali");
        assertThat(u.getLastName()).isNull();
        assertThat(u.getUsername()).isEqualTo("ali");
        assertThat(u.getLanguageCode()).isEqualTo("uz");
        assertThat(u.getPhone()).isEqualTo("998901112233");
        assertThat(contexts).singleElement().satisfies(ctx ->
                assertThat(ctx.getAttributes()).containsEntry("telegram.botUserId", TENANT_ID));
    }

    @Test
    void aTenantCreatesAnAbsentUserFromItsInitData() throws Exception {
        assertThat(session(TENANT_TOKEN, TENANT_ID).getResponse().getStatus()).isEqualTo(200);
        assertThat(stored().getFirstName()).isEqualTo("Mallory");
    }

    @Test
    void aTenantCannotReplaceAStoredPhone() throws Exception {
        existing("998901112233");

        MvcResult r = tenantPhone("998909999999");

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("phone").asText()).isEqualTo("998901112233");
        assertThat(stored().getPhone()).isEqualTo("998901112233");
        assertThat(stored().getFirstName()).isEqualTo("Ali");
    }

    @Test
    void aTenantFillsABlankPhoneButLeavesTheNames() throws Exception {
        existing(null);

        MvcResult r = tenantPhone("998909999999");

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(stored().getPhone()).isEqualTo("998909999999");
        assertThat(stored().getFirstName()).isEqualTo("Ali");
        assertThat(stored().getUsername()).isEqualTo("ali");
    }

    @Test
    void aTenantClaimNeverRewritesTheUserAndTellsTheHandlerWhichBot() throws Exception {
        existing("998901112233");
        var created = tenantSessions.create("1.2.3.4", "ua");

        MvcResult r = mvc.perform(post("/api/shop/miniapp/claim")
                .header("Authorization", "tma " + initData(TENANT_TOKEN))
                .header(AbstractMiniAppAuthController.BOT_ID_HEADER, String.valueOf(TENANT_ID))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("token", created.rawToken())))).andReturn();

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(stored().getFirstName()).isEqualTo("Ali");
        assertThat(stored().getUsername()).isEqualTo("ali");
        assertThat(contexts).singleElement().satisfies(ctx ->
                assertThat(ctx.getAttributes()).containsEntry("telegram.botUserId", TENANT_ID));
    }

    @Test
    void thePrimaryBotStillRefreshesTheProfile() throws Exception {
        existing("998901112233");

        assertThat(session(TestInitData.TOKEN, null).getResponse().getStatus()).isEqualTo(200);

        assertThat(stored().getFirstName()).isEqualTo("Mallory");
        assertThat(stored().getUsername()).isEqualTo("mallory");
        assertThat(stored().getLanguageCode()).isEqualTo("en");
        assertThat(contexts).singleElement().satisfies(ctx ->
                assertThat(ctx.getAttributes()).containsEntry("telegram.botUserId", 123L));
    }
}
