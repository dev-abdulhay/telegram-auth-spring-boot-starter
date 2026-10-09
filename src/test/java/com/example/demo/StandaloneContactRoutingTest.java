package com.example.demo;

import com.example.demo.DefaultAuthFlowOptionsTest.RecordingBot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.flow.FlowMessages;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Spec §6.2: how a contact with no login in progress reaches the Mini App layer. */
class StandaloneContactRoutingTest {

    private static final ObjectMapper M = new ObjectMapper();
    private static final long USER = 555L;

    record Env(RecordingBot bot, TelegramBotModule module, DemoSessionService sessions) {}

    private static Env env() {
        RecordingBot bot = new RecordingBot();
        TelegramBotModule module = TelegramBotModule.builder("123:ABC", "demo_bot")
                .bot(bot)
                .approveHandler((info, ctx) -> new AuthApproveResult(Map.of()))
                .build();
        DemoSessionService sessions = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), module);
        new DefaultAuthFlow<>(new DemoUserService(new StubUserRepo()), sessions, module,
                DefaultAuthFlow.Options.builder().requireContact(true)
                        .codeConfirmation(CodeConfirmation.OFF).build());
        return new Env(bot, module, sessions);
    }

    private static JsonNode start(String raw) throws Exception {
        return M.readTree(M.writeValueAsString(Map.of("message", Map.of(
                "text", "/start " + raw,
                "chat", Map.of("id", USER, "type", "private"),
                "from", Map.of("id", USER, "first_name", "Ali", "language_code", "uz")))));
    }

    private static JsonNode contact() throws Exception {
        return M.readTree(M.writeValueAsString(Map.of("message", Map.of(
                "chat", Map.of("id", USER, "type", "private"),
                "from", Map.of("id", USER, "first_name", "Ali", "language_code", "uz"),
                "contact", Map.of("user_id", USER, "phone_number", "+998901234567")))));
    }

    @Test
    void contactWithNoPendingLoginGoesToTheStandaloneHandler() throws Exception {
        Env e = env();
        AtomicReference<JsonNode> standalone = new AtomicReference<>();
        AtomicReference<JsonNode> fallback = new AtomicReference<>();
        e.module().setStandaloneContactHandler(standalone::set);
        e.module().fallback(fallback::set);

        e.module().getContactHandler().accept(contact());

        assertThat(standalone.get()).isNotNull();
        assertThat(fallback.get()).isNull();
    }

    @Test
    void contactWithNoPendingLoginAndNoStandaloneHandlerStillGoesToTheFallback() throws Exception {
        Env e = env();
        AtomicReference<JsonNode> fallback = new AtomicReference<>();
        e.module().fallback(fallback::set);

        e.module().getContactHandler().accept(contact());

        assertThat(fallback.get()).isNotNull();
    }

    @Test
    void contactDuringALoginStillCompletesTheLogin() throws Exception {
        Env e = env();
        AtomicReference<JsonNode> standalone = new AtomicReference<>();
        e.module().setStandaloneContactHandler(standalone::set);
        var created = e.sessions().create("ip", "ua");

        e.module().getCommands().get("/start").accept(start(created.rawToken()));
        e.module().getContactHandler().accept(contact());

        assertThat(standalone.get()).isNull();
        assertThat(((BaseAuthSession) created.entity()).getStatus()).isEqualTo(BaseAuthSession.Status.APPROVED);
    }

    @Test
    void miniAppContactSavedTextExistsInAllLanguages() {
        assertThat(FlowMessages.text(FlowMessages.Key.MINI_APP_CONTACT_SAVED, "uz"))
                .isEqualTo("Raqamingiz saqlandi. Ilovaga qayting.");
        assertThat(FlowMessages.text(FlowMessages.Key.MINI_APP_CONTACT_SAVED, "ru"))
                .isEqualTo("Номер сохранён. Вернитесь в приложение.");
        assertThat(FlowMessages.text(FlowMessages.Key.MINI_APP_CONTACT_SAVED, "en"))
                .isEqualTo("Your number is saved. Return to the app.");
    }
}
