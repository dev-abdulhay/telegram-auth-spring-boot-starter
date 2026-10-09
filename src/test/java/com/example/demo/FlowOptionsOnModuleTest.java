package com.example.demo;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;

import static org.assertj.core.api.Assertions.assertThat;

class FlowOptionsOnModuleTest {

    @Test
    void defaultAuthFlowPublishesItsOptionsOnTheModule() {
        TelegramBotModule m = TelegramBotModule.builder("123:ABC", "demo_bot")
                .bot(new TelegramBot(HttpClient.newHttpClient(), "x") {
                    @Override public void sendMessage(long chatId, String text) { }
                })
                .build();
        assertThat(m.getFlowOptions()).isNull();

        DefaultAuthFlow.Options opts = DefaultAuthFlow.Options.builder()
                .requireContact(true).codeConfirmation(CodeConfirmation.TYPED).build();
        new DefaultAuthFlow<>(new DemoUserService(new StubUserRepo()),
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m), m, opts);

        assertThat(m.getFlowOptions()).isSameAs(opts);
    }
}
