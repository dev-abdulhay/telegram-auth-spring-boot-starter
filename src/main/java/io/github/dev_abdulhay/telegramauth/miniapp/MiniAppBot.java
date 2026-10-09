package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.service.AbstractSessionService;
import io.github.dev_abdulhay.telegramauth.service.AbstractTelegramUserService;

/**
 * The bot a Mini App request belongs to: its id, the token that signs its
 * initData, and the services that act for it. {@code users} is shared by every
 * bot — the user table is not tenant-scoped.
 */
public record MiniAppBot<U extends BaseTelegramUser, S extends BaseAuthSession>(
        long botUserId,
        String token,
        AbstractSessionService<U, S> sessions,
        AbstractTelegramUserService<U> users,
        TelegramBotModule module) {

    /**
     * The module's bot id: {@code botUserId} when the builder set it, otherwise the
     * numeric prefix of a standard {@code <id>:<secret>} bot token.
     *
     * @throws IllegalStateException when neither is available
     */
    public static long idOf(TelegramBotModule module) {
        if (module.getBotUserId() != null) {
            return module.getBotUserId();
        }
        String token = module.getBotToken();
        int colon = (token == null) ? -1 : token.indexOf(':');
        if (colon > 0) {
            try {
                return Long.parseLong(token.substring(0, colon));
            } catch (NumberFormatException ignored) {
                // fall through to the error below
            }
        }
        throw new IllegalStateException("cannot tell the bot id of module @" + module.getUsername()
                + ": set botUserId(...) on its builder or use a standard '<id>:<secret>' bot token");
    }

    /** Event-bus key a {@code PHONE_LINKED} event for this user is published on. */
    public static String phoneKey(long botUserId, long telegramId) {
        return "phone:" + botUserId + ":" + telegramId;
    }

    public String phoneKey(long telegramId) {
        return phoneKey(botUserId, telegramId);
    }

    /**
     * The options of the {@code DefaultAuthFlow} wired to this bot's module, or
     * {@link DefaultAuthFlow.Options#defaults()} when the host wired none.
     */
    public DefaultAuthFlow.Options flowOptions() {
        DefaultAuthFlow.Options o = module.getFlowOptions();
        return (o != null) ? o : DefaultAuthFlow.Options.defaults();
    }
}
