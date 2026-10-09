package com.example.demo;

import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AuthChannelTest {

    private static TelegramBotModule module(AtomicReference<AuthContext> seen) {
        return TelegramBotModule.builder("123:ABC", "demo_bot")
                .bot(new TelegramBot(HttpClient.newHttpClient(), "x") {
                    @Override public void sendMessage(long chatId, String text) { }
                })
                .approveHandler((info, ctx) -> { seen.set(ctx); return new AuthApproveResult(Map.of()); })
                .build();
    }

    @Test
    void legacyConstructorsReportTheBotChannel() {
        assertThat(new AuthContext("ip", "ua").getChannel()).isEqualTo(AuthChannel.BOT);
        assertThat(new AuthContext("ip", "ua", "ref").getChannel()).isEqualTo(AuthChannel.BOT);
        assertThat(new AuthContext("ip", "ua", "ref", null).getChannel()).isEqualTo(AuthChannel.BOT);
        assertThat(new AuthContext("ip", "ua", "ref", AuthChannel.MINI_APP).getChannel())
                .isEqualTo(AuthChannel.MINI_APP);
    }

    @Test
    void twoArgApproveStillReportsTheBotChannel() {
        AtomicReference<AuthContext> seen = new AtomicReference<>();
        TelegramBotModule m = module(seen);
        DemoSessionService svc = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m);
        var created = svc.create("1.2.3.4", "UA");
        DemoUser u = new DemoUser();
        u.setTelegramId(5L);

        assertThat(svc.approve(svc.hash(created.rawToken()), u)).isTrue();
        assertThat(seen.get().getChannel()).isEqualTo(AuthChannel.BOT);
    }

    @Test
    void channelOverloadReachesTheHandlerWithTheSessionDetails() {
        AtomicReference<AuthContext> seen = new AtomicReference<>();
        TelegramBotModule m = module(seen);
        DemoSessionService svc = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m);
        var created = svc.create("1.2.3.4", "UA", "cart:7");
        DemoUser u = new DemoUser();
        u.setTelegramId(5L);

        assertThat(svc.approve(svc.hash(created.rawToken()), u, AuthChannel.MINI_APP_CLAIM)).isTrue();
        assertThat(seen.get().getChannel()).isEqualTo(AuthChannel.MINI_APP_CLAIM);
        assertThat(seen.get().getHostRef()).isEqualTo("cart:7");
        assertThat(seen.get().getIpAddress()).isEqualTo("1.2.3.4");
        assertThat(seen.get().getUserAgent()).isEqualTo("UA");
    }

    @Test
    void phoneLinkedEventCarriesThePhone() {
        AuthEvent ev = AuthEvent.phoneLinked("998901234567");
        assertThat(ev.type()).isEqualTo(AuthEvent.Type.PHONE_LINKED);
        assertThat(ev.payload()).containsEntry("phone", "998901234567");
    }
}
