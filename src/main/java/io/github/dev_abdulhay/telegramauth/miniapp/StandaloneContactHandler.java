package io.github.dev_abdulhay.telegramauth.miniapp;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.FlowMessages;
import io.github.dev_abdulhay.telegramauth.flow.FlowMessages.Key;
import io.github.dev_abdulhay.telegramauth.service.AbstractTelegramUserService;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/**
 * Saves a phone number shared in the bot chat when no login is in progress —
 * the guaranteed path for a Mini App that asked the user to send their contact.
 * Publishes {@code PHONE_LINKED} on {@code phone:<botUserId>:<telegramId>} so a
 * waiting {@code /miniapp/phone/wait} returns.
 *
 * <p>Private chats only; only the sender's own contact; a {@code BLOCKED} user is
 * never touched; an unknown user is created only when {@code createUserOnContact}
 * is on. Override {@link #msg(Key, String)} to change the chat reply.
 */
public class StandaloneContactHandler<U extends BaseTelegramUser> implements Consumer<JsonNode> {

    private static final Logger log = LoggerFactory.getLogger(StandaloneContactHandler.class);
    private static final String REMOVE_KEYBOARD = "{\"remove_keyboard\":true}";

    protected final TelegramBotModule module;
    protected final AbstractTelegramUserService<U> users;
    private final boolean createUserOnContact;
    private final long botUserId;

    public StandaloneContactHandler(TelegramBotModule module, AbstractTelegramUserService<U> users,
                                    boolean createUserOnContact) {
        this.module = module;
        this.users = users;
        this.createUserOnContact = createUserOnContact;
        this.botUserId = MiniAppBot.idOf(module);
    }

    /** Registers this handler on its module and returns it. */
    public StandaloneContactHandler<U> install() {
        module.setStandaloneContactHandler(this);
        return this;
    }

    @Override
    public void accept(JsonNode update) {
        JsonNode message = update.path("message");
        JsonNode from = message.path("from");
        long userId = from.path("id").asLong();
        String lang = FlowMessages.resolveLang(from.path("language_code").asText(null));
        if (!isPrivateChat(message)) {
            log.debug("standalone contact outside a private chat ignored");
            return;
        }
        JsonNode contact = message.path("contact");
        if (contact.path("user_id").asLong() != userId) {
            module.getBot().sendMessage(userId, msg(Key.CONTACT_NOT_OWN, lang));
            return;
        }
        String phone = contact.path("phone_number").asText("");
        if (phone.startsWith("+")) phone = phone.substring(1);
        if (phone.isEmpty()) {
            log.debug("standalone contact without a phone number ignored, telegramId={}", userId);
            return;
        }

        U existing = users.findByTelegramId(userId).orElse(null);
        if (existing == null && !createUserOnContact) {
            log.debug("standalone contact from unknown telegramId={} ignored (create-user-on-contact=false)", userId);
            return;
        }
        if (existing != null && existing.getStatus() == BaseTelegramUser.Status.BLOCKED) {
            log.debug("standalone contact from BLOCKED telegramId={} ignored", userId);
            return;
        }

        users.register(userId, phone,
                from.path("first_name").asText(null),
                from.path("last_name").asText(null),
                from.path("username").asText(null),
                from.path("language_code").asText("uz"));
        MiniAppEvents.publishAfterCommit(module.getBus(), MiniAppBot.phoneKey(botUserId, userId),
                AuthEvent.phoneLinked(phone));
        module.getBot().sendMessage(userId, msg(Key.MINI_APP_CONTACT_SAVED, lang), REMOVE_KEYBOARD);
    }

    /** Override point for custom wording; defaults to the built-in 3-language table. */
    protected String msg(Key key, String lang) {
        return FlowMessages.text(key, lang);
    }

    private static boolean isPrivateChat(JsonNode message) {
        long userId = message.path("from").path("id").asLong();
        long chatId = message.path("chat").path("id").asLong();
        String type = message.path("chat").path("type").asText("");
        return userId != 0 && chatId == userId && (type.isEmpty() || "private".equals(type));
    }
}
