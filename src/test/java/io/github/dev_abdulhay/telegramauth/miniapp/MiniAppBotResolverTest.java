package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.example.demo.DemoSessionService;
import com.example.demo.DemoUser;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import io.github.dev_abdulhay.telegramauth.whitelabel.RunningBot;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MiniAppBotResolverTest {

    private static TelegramBotModule module(String token, Long botUserId) {
        return TelegramBotModule.builder(token, "bot_" + token.substring(0, token.indexOf(':')))
                .bot(new TelegramBot(HttpClient.newHttpClient(), token) {
                    @Override public void sendMessage(long chatId, String text) { }
                })
                .botUserId(botUserId)
                .build();
    }

    private final DemoUserService users = new DemoUserService(new StubUserRepo());
    private final TelegramBotModule primaryModule = module("123:ABC", null);
    private final DemoSessionService primarySessions =
            new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), primaryModule);
    private final TelegramBotModule tenantModule = module("555:CHILD", 555L);
    private final RunningBot<DemoUser, DemoSession> tenant = new RunningBot<>(tenantModule,
            new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), tenantModule));
    private final List<TelegramBotModule> resolved = new ArrayList<>();

    private MiniAppBotResolver<DemoUser, DemoSession> resolver() {
        return new MiniAppBotResolver<>(primarySessions, users, primaryModule,
                id -> id == 555L ? Optional.of(tenant) : Optional.empty(), resolved::add);
    }

    @Test
    void noBotIdOrThePrimaryIdResolvesThePrimaryModule() {
        MiniAppBotResolver<DemoUser, DemoSession> r = resolver();
        assertThat(r.resolve(null).botUserId()).isEqualTo(123L);
        assertThat(r.resolve(null).token()).isEqualTo("123:ABC");
        assertThat(r.resolve(123L).sessions()).isSameAs(primarySessions);
        assertThat(resolved).containsExactly(primaryModule); // installed once, in the constructor
    }

    @Test
    void aTenantIdResolvesTheTenantTokenAndSessions() {
        MiniAppBotResolver<DemoUser, DemoSession> r = resolver();
        MiniAppBot<DemoUser, DemoSession> bot = r.resolve(555L);
        assertThat(bot.token()).isEqualTo("555:CHILD");
        assertThat(bot.sessions()).isSameAs(tenant.sessionService());
        assertThat(bot.users()).isSameAs(users);
        assertThat(resolved).containsExactly(primaryModule, tenantModule);
    }

    @Test
    void anUnknownBotIdIsUnauthorized() {
        assertThatThrownBy(() -> resolver().resolve(777L))
                .isInstanceOfSatisfying(MiniAppInitDataException.class,
                        e -> assertThat(e.getReason()).isEqualTo(Reason.UNKNOWN_BOT));
        MiniAppBotResolver<DemoUser, DemoSession> noTenants =
                new MiniAppBotResolver<>(primarySessions, users, primaryModule, null, null);
        assertThatThrownBy(() -> noTenants.resolve(555L)).isInstanceOf(MiniAppInitDataException.class);
    }

    @Test
    void aTenantWithoutATokenIsUnauthorizedNotAFallback() {
        for (String token : new String[] {"", "   "}) {
            TelegramBotModule m = TelegramBotModule.builder(token, "x")
                    .bot(new TelegramBot(HttpClient.newHttpClient(), "123:ABC") { })
                    .botUserId(555L).build();
            RunningBot<DemoUser, DemoSession> rb = new RunningBot<>(m, tenant.sessionService());
            MiniAppBotResolver<DemoUser, DemoSession> r = new MiniAppBotResolver<>(
                    primarySessions, users, primaryModule, id -> Optional.of(rb), null);
            assertThatThrownBy(() -> r.resolve(555L))
                    .isInstanceOfSatisfying(MiniAppInitDataException.class,
                            e -> assertThat(e.getReason()).isEqualTo(Reason.UNKNOWN_BOT));
        }
    }

    @Test
    void idOfPrefersTheExplicitBotUserIdAndFallsBackToTheTokenPrefix() {
        assertThat(MiniAppBot.idOf(module("123:ABC", 999L))).isEqualTo(999L);
        assertThat(MiniAppBot.idOf(module("123:ABC", null))).isEqualTo(123L);
        TelegramBotModule bad = TelegramBotModule.builder("garbage", "x")
                .bot(new TelegramBot(HttpClient.newHttpClient(), "garbage") { }).build();
        assertThatThrownBy(() -> MiniAppBot.idOf(bad)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void phoneKeyAndFlowOptions() {
        MiniAppBot<DemoUser, DemoSession> bot = resolver().primary();
        assertThat(bot.phoneKey(42L)).isEqualTo("phone:123:42");
        assertThat(bot.flowOptions().codeConfirmation()).isEqualTo(CodeConfirmation.BUTTON); // defaults
        DefaultAuthFlow.Options typed = DefaultAuthFlow.Options.builder()
                .codeConfirmation(CodeConfirmation.TYPED).build();
        primaryModule.setFlowOptions(typed);
        assertThat(bot.flowOptions()).isSameAs(typed);
    }
}
