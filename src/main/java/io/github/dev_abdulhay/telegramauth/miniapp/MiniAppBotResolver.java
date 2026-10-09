package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;
import io.github.dev_abdulhay.telegramauth.service.AbstractSessionService;
import io.github.dev_abdulhay.telegramauth.service.AbstractTelegramUserService;
import io.github.dev_abdulhay.telegramauth.whitelabel.RunningBot;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongFunction;

/**
 * Picks the bot a Mini App request is for. No {@code botId}, or the primary
 * module's own id, means the primary module; any other id must be a running
 * white-label tenant, otherwise the request is unauthorized — never "not
 * found", which would reveal which bots exist.
 */
public class MiniAppBotResolver<U extends BaseTelegramUser, S extends BaseAuthSession> {

    private final MiniAppBot<U, S> primary;
    private final AbstractTelegramUserService<U> users;
    private final LongFunction<Optional<RunningBot<U, S>>> tenants;
    private final Consumer<TelegramBotModule> onResolve;

    /**
     * @param tenants   tenant lookup (usually {@code TenantBotRegistry::runningBot}); {@code null} = no tenants
     * @param onResolve run once for the primary module now and for each tenant module
     *                  on every resolution (must be idempotent); {@code null} = nothing
     */
    public MiniAppBotResolver(AbstractSessionService<U, S> sessions,
                              AbstractTelegramUserService<U> users,
                              TelegramBotModule module,
                              LongFunction<Optional<RunningBot<U, S>>> tenants,
                              Consumer<TelegramBotModule> onResolve) {
        this.users = users;
        this.tenants = (tenants != null) ? tenants : id -> Optional.empty();
        this.onResolve = (onResolve != null) ? onResolve : m -> { };
        this.primary = new MiniAppBot<>(MiniAppBot.idOf(module), module.getBotToken(), sessions, users, module);
        this.onResolve.accept(module);
    }

    public MiniAppBot<U, S> primary() {
        return primary;
    }

    /** @throws MiniAppInitDataException with {@code UNKNOWN_BOT} for an id that is not running or has no token */
    public MiniAppBot<U, S> resolve(Long botId) {
        if (botId == null || botId == primary.botUserId()) {
            return primary;
        }
        RunningBot<U, S> rb = tenants.apply(botId)
                .orElseThrow(() -> new MiniAppInitDataException(Reason.UNKNOWN_BOT));
        String token = rb.module().getBotToken();
        if (token == null || token.isBlank()) {
            throw new MiniAppInitDataException(Reason.UNKNOWN_BOT);
        }
        onResolve.accept(rb.module());
        return new MiniAppBot<>(botId, token, rb.sessionService(), users, rb.module());
    }
}
