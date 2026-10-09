package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.example.demo.DemoSessionService;
import com.example.demo.DemoUser;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

/**
 * One primary bot ({@code 123:ABC}), a DefaultAuthFlow with the given options,
 * stub repositories, and the Mini App controller under {@code /api/shop}.
 */
final class MiniAppHarness {

    static final ObjectMapper JSON = new ObjectMapper();

    @RestController
    @RequestMapping("/api/shop")
    static class TestMiniAppController extends AbstractMiniAppAuthController<DemoUser, DemoSession> {
        TestMiniAppController(DemoSessionService s, DemoUserService u, TelegramBotModule m,
                              TelegramMiniAppProperties p) {
            super(s, u, m, p);
        }
    }

    final List<AuthContext> contexts = new CopyOnWriteArrayList<>();
    final List<TelegramUserInfo> approved = new CopyOnWriteArrayList<>();
    volatile boolean handlerThrows;
    final RecordingBot bot = new RecordingBot();
    final TelegramBotModule module;
    final StubUserRepo userRepo = new StubUserRepo();
    final DemoUserService users = new DemoUserService(userRepo);
    final DemoSessionService sessions;
    final TelegramMiniAppProperties props = new TelegramMiniAppProperties();
    final TestMiniAppController controller;
    final MockMvc mvc;

    MiniAppHarness(DefaultAuthFlow.Options options) {
        this(options, b -> b);
    }

    /** @param customize extra builder settings for the primary module */
    MiniAppHarness(DefaultAuthFlow.Options options, UnaryOperator<TelegramBotModule.Builder> customize) {
        module = customize.apply(TelegramBotModule.builder(TestInitData.TOKEN, "demo_bot"))
                .bot(bot)
                .approveHandler((info, ctx) -> {
                    if (handlerThrows) throw new IllegalStateException("boom");
                    approved.add(info);
                    contexts.add(ctx);
                    return new AuthApproveResult(Map.of("tgId", info.telegramId()));
                })
                .build();
        sessions = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), module);
        new DefaultAuthFlow<>(users, sessions, module, options);
        props.setEnabled(true);
        controller = new TestMiniAppController(sessions, users, module, props);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    static String initData(long userId) {
        return TestInitData.initData(userId, Instant.now().getEpochSecond(), null);
    }

    static String tma(long userId) {
        return "tma " + initData(userId);
    }

    static String tma(long userId, long authDate) {
        return "tma " + TestInitData.initData(userId, authDate, null);
    }

    DemoUser user(long telegramId, String phone, BaseTelegramUser.Status status) {
        DemoUser u = new DemoUser();
        u.setTelegramId(telegramId);
        u.setFirstName("Ali");
        u.setPhone(phone);
        u.setStatus(status);
        return userRepo.save(u);
    }

    static JsonNode body(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return s.isEmpty() ? JSON.nullNode() : JSON.readTree(s);
    }
}
