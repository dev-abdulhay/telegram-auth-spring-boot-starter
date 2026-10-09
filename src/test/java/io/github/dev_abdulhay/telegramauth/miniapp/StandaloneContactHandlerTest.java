package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSessionService;
import com.example.demo.DemoUser;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.bot.BotUpdateDispatcher;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.flow.FlowMessages;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class StandaloneContactHandlerTest {

    private static final ObjectMapper M = new ObjectMapper();
    private static final long USER = 42L;

    private final RecordingBot bot = new RecordingBot();
    private final TelegramBotModule module = TelegramBotModule.builder(TestInitData.TOKEN, "demo_bot").bot(bot).build();
    private final StubUserRepo userRepo = new StubUserRepo();
    private final DemoUserService users = new DemoUserService(userRepo);
    private final AtomicReference<AuthEvent> published = new AtomicReference<>();

    private StandaloneContactHandler<DemoUser> handler(boolean createUserOnContact) {
        module.getBus().subscribe(MiniAppBot.phoneKey(123L, USER), published::set);
        return new StandaloneContactHandler<>(module, users, createUserOnContact).install();
    }

    private DemoUser existing(BaseTelegramUser.Status status, String phone) {
        DemoUser u = new DemoUser();
        u.setTelegramId(USER);
        u.setFirstName("Ali");
        u.setStatus(status);
        u.setPhone(phone);
        return userRepo.save(u);
    }

    private static JsonNode contact(long chatId, String chatType, long contactUserId) throws Exception {
        return M.readTree(M.writeValueAsString(Map.of("message", Map.of(
                "chat", Map.of("id", chatId, "type", chatType),
                "from", Map.of("id", USER, "first_name", "Ali", "language_code", "ru"),
                "contact", Map.of("user_id", contactUserId, "phone_number", "+998901234567")))));
    }

    @Test
    void ownContactFromAKnownUserStoresThePhoneAndPublishes() throws Exception {
        existing(BaseTelegramUser.Status.ACTIVE, null);
        handler(false).accept(contact(USER, "private", USER));

        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("998901234567");
        assertThat(published.get().type()).isEqualTo(AuthEvent.Type.PHONE_LINKED);
        assertThat(published.get().payload()).containsEntry("phone", "998901234567");
        assertThat(bot.sent).last().extracting(RecordingBot.Sent::text)
                .isEqualTo(FlowMessages.text(FlowMessages.Key.MINI_APP_CONTACT_SAVED, "ru"));
        assertThat(module.getStandaloneContactHandler()).isNotNull();
    }

    @Test
    void someoneElsesContactIsRefused() throws Exception {
        existing(BaseTelegramUser.Status.ACTIVE, null);
        handler(false).accept(contact(USER, "private", 99L));

        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isNull();
        assertThat(published.get()).isNull();
        assertThat(bot.sent).last().extracting(RecordingBot.Sent::text)
                .isEqualTo(FlowMessages.text(FlowMessages.Key.CONTACT_NOT_OWN, "ru"));
    }

    @Test
    void groupChatsAreSilentlyIgnored() throws Exception {
        existing(BaseTelegramUser.Status.ACTIVE, null);
        handler(false).accept(contact(-100L, "group", USER));

        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isNull();
        assertThat(bot.sent).isEmpty();
        assertThat(published.get()).isNull();
    }

    @Test
    void unknownUserIsIgnoredUnlessCreateUserOnContact() throws Exception {
        handler(false).accept(contact(USER, "private", USER));
        assertThat(users.findByTelegramId(USER)).isEmpty();
        assertThat(published.get()).isNull();

        handler(true).accept(contact(USER, "private", USER));
        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("998901234567");
    }

    @Test
    void blockedUserIsLeftUntouched() throws Exception {
        existing(BaseTelegramUser.Status.BLOCKED, "111");
        handler(true).accept(contact(USER, "private", USER));

        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("111");
        assertThat(published.get()).isNull();
    }

    @Test
    void withAFlowThatDoesNotRequireContactTheDispatcherStillReachesTheHandler() throws Exception {
        existing(BaseTelegramUser.Status.ACTIVE, null);
        new DefaultAuthFlow<>(users, new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), module),
                module, DefaultAuthFlow.Options.builder().codeConfirmation(CodeConfirmation.OFF).build());
        handler(false);

        String json = "{\"ok\":true,\"result\":[{\"update_id\":1,\"message\":"
                + M.writeValueAsString(contact(USER, "private", USER).get("message")) + "}]}";
        new BotUpdateDispatcher(module).dispatch(json);

        assertThat(users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("998901234567");
    }
}
