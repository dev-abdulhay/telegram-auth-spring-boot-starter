package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppMeResponse;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppPhoneRequest;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppPhoneResponse;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppSessionRequest;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppSessionResponse;
import io.github.dev_abdulhay.telegramauth.service.AbstractSessionService;
import io.github.dev_abdulhay.telegramauth.service.AbstractTelegramUserService;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import io.github.dev_abdulhay.telegramauth.service.AuthEventBus;
import io.github.dev_abdulhay.telegramauth.web.ClientIps;
import io.github.dev_abdulhay.telegramauth.whitelabel.TenantBotRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.context.request.async.DeferredResult;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Mini App REST surface, generic over the host's user/session subtypes. NOT a
 * bean itself — the host subclass adds {@code @RestController} and
 * {@code @RequestMapping(prefix)}, exactly like {@code AbstractTelegramAuthController}.
 *
 * <p>Identity on every endpoint but {@code /miniapp/session} comes from an
 * {@code Authorization: tma <initData>} header, validated on each request. That
 * header is a bearer credential for {@code request-ttl}: this class never logs
 * it, and the host must keep it out of its access logs too.
 *
 * <p>White-label: pass the {@link TenantBotRegistry} and send the tenant's id in
 * {@code botId} (session body) or the {@value #BOT_ID_HEADER} header; an unknown
 * or stopped tenant is {@code 401}.
 */
public abstract class AbstractMiniAppAuthController<U extends BaseTelegramUser, S extends BaseAuthSession> {

    public static final String BOT_ID_HEADER = "X-Telegram-Bot-Id";

    private static final Logger log = LoggerFactory.getLogger(AbstractMiniAppAuthController.class);
    private static final String TMA_SCHEME = "tma";

    protected final AbstractTelegramUserService<U> userService;
    protected final TelegramMiniAppProperties properties;
    protected final MiniAppInitDataValidator validator = new MiniAppInitDataValidator();
    protected final MiniAppBotResolver<U, S> bots;

    /** Open {@code /miniapp/phone/wait} requests per {@code phone:<bot>:<user>} key. */
    private final ConcurrentHashMap<String, Integer> waiters = new ConcurrentHashMap<>();

    protected AbstractMiniAppAuthController(AbstractSessionService<U, S> sessionService,
                                            AbstractTelegramUserService<U> userService,
                                            TelegramBotModule module,
                                            TelegramMiniAppProperties properties) {
        this(sessionService, userService, module, properties, null);
    }

    /**
     * @param tenants white-label registry, or {@code null} when the host serves only its own bot.
     *                {@link #contactHandlerFor} is called from here, so an override must not
     *                rely on subclass fields.
     * @throws IllegalStateException when {@code telegram.mini-app.enabled} is not {@code true}
     */
    protected AbstractMiniAppAuthController(AbstractSessionService<U, S> sessionService,
                                            AbstractTelegramUserService<U> userService,
                                            TelegramBotModule module,
                                            TelegramMiniAppProperties properties,
                                            TenantBotRegistry<U, S> tenants) {
        if (properties == null || !properties.isEnabled()) {
            throw new IllegalStateException(getClass().getSimpleName() + " requires "
                    + "telegram.mini-app.enabled=true; set it, or remove the Mini App controller bean");
        }
        this.userService = userService;
        this.properties = properties;
        this.bots = new MiniAppBotResolver<>(sessionService, userService, module,
                tenants == null ? null : tenants::runningBot, this::installContactHandler);
    }

    /**
     * Builds the handler that saves phones shared in this bot's chat outside a
     * login. Override to customise its chat reply via a subclass of
     * {@link StandaloneContactHandler}.
     */
    protected StandaloneContactHandler<U> contactHandlerFor(TelegramBotModule module) {
        return new StandaloneContactHandler<>(module, userService, properties.isCreateUserOnContact());
    }

    private void installContactHandler(TelegramBotModule module) {
        if (module.getStandaloneContactHandler() == null) {
            contactHandlerFor(module).install();
        }
    }

    /**
     * Sign-in from inside the Mini App. Every call is a fresh sign-in and calls the
     * approve handler again; nothing is stored but the user upsert.
     */
    @PostMapping("/miniapp/session")
    public MiniAppSessionResponse session(@RequestBody(required = false) MiniAppSessionRequest body,
                                          HttpServletRequest req) {
        Long botId = (body != null && body.botId() != null) ? body.botId() : headerBotId(req);
        MiniAppBot<U, S> bot = bots.resolve(botId);
        MiniAppInitData data = validator.validateInitData(
                body == null ? null : body.initData(), bot.token(), properties.getLoginTtl());

        U user = registerFrom(data.user(), null);
        if (isBlocked(user)) {
            throw blocked();
        }
        if (bot.flowOptions().requireContact() && isBlank(user.getPhone())) {
            return new MiniAppSessionResponse("PHONE_REQUIRED", null, false, data.startParam());
        }

        AuthContext ctx = new AuthContext(clientIp(req), req.getHeader(HttpHeaders.USER_AGENT), null, AuthChannel.MINI_APP);
        AuthApproveResult result;
        try {
            result = bot.module().getApproveHandler().onApprove(infoOf(user), ctx);
        } catch (RuntimeException e) {
            log.error("host approve handler threw on a Mini App sign-in, telegramId={}", user.getTelegramId(), e);
            throw approveFailed();
        }
        Map<String, Object> payload = (result == null || result.payload() == null) ? Map.of() : result.payload();
        return new MiniAppSessionResponse("APPROVED", payload, !isBlank(user.getPhone()), data.startParam());
    }

    @GetMapping("/miniapp/me")
    public MiniAppMeResponse me(HttpServletRequest req) {
        Authed<U, S> a = authenticate(req, properties.getRequestTtl());
        U user = userService.findByTelegramId(a.telegramId()).orElse(null);
        if (isBlocked(user)) {
            throw blocked();
        }
        String phone = user == null ? null : user.getPhone();
        return new MiniAppMeResponse(a.telegramId(), !isBlank(phone), isBlank(phone) ? null : phone);
    }

    /**
     * Fast path: the signed contact {@code Telegram.WebApp.requestContact} hands the
     * page. That callback shape is not documented by Telegram, so a client must fall
     * back to {@code /miniapp/phone/wait} on any non-200.
     */
    @PostMapping("/miniapp/phone")
    public MiniAppPhoneResponse phone(@RequestBody(required = false) MiniAppPhoneRequest body,
                                      HttpServletRequest req) {
        Authed<U, S> a = authenticate(req, properties.getRequestTtl());
        MiniAppContact contact = validator.validateContact(
                body == null ? null : body.contact(), a.bot().token(), properties.getRequestTtl());
        if (contact.userId() != a.telegramId()) {
            throw new MiniAppHttpException(HttpStatus.FORBIDDEN, Map.of("error", "contact_not_own"));
        }
        if (isBlocked(userService.findByTelegramId(a.telegramId()).orElse(null))) {
            throw blocked();
        }
        registerFrom(a.data().user(), contact.phone());
        MiniAppEvents.publishAfterCommit(a.bot().module().getBus(), a.bot().phoneKey(a.telegramId()),
                AuthEvent.phoneLinked(contact.phone()));
        return new MiniAppPhoneResponse(true, contact.phone());
    }

    /**
     * Guaranteed path: waits until the user's phone is known, typically because
     * they sent their contact to the bot. JVM-local like {@code /session/{token}/poll}:
     * with several replicas, the contact and the wait must land on the same one.
     */
    @GetMapping("/miniapp/phone/wait")
    public DeferredResult<ResponseEntity<MiniAppPhoneResponse>> waitForPhone(
            @RequestParam(defaultValue = "15") long timeout, HttpServletRequest req) {
        Authed<U, S> a = authenticate(req, properties.getRequestTtl());
        long telegramId = a.telegramId();
        U user = userService.findByTelegramId(telegramId).orElse(null);
        if (isBlocked(user)) {
            throw blocked();
        }
        String known = phoneOf(user);
        if (known != null) {
            return immediate(ResponseEntity.ok(new MiniAppPhoneResponse(true, known)));
        }
        String key = a.bot().phoneKey(telegramId);
        if (!acquireWaitSlot(key)) {
            return immediate(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build());
        }

        // milliseconds, so a sub-second max is respected; a request of 0 or less still waits 1s (or the max if lower)
        long millis = Math.min(Math.max(1, timeout) * 1000, properties.getPhoneWaitMaxTimeout().toMillis());
        DeferredResult<ResponseEntity<MiniAppPhoneResponse>> result = new DeferredResult<>(millis);
        AuthEventBus bus = a.bot().module().getBus();
        AtomicBoolean released = new AtomicBoolean();
        // one named listener, so unsubscribe removes exactly what subscribe added
        AtomicReference<Consumer<AuthEvent>> listener = new AtomicReference<>();
        // runs exactly once, whichever way the wait ends: event, timeout, error or completion
        Runnable cleanup = () -> {
            if (released.compareAndSet(false, true)) {
                bus.unsubscribe(key, listener.get());
                releaseWaitSlot(key);
            }
        };
        listener.set(ev -> {
            if (ev.type() == AuthEvent.Type.PHONE_LINKED) {
                result.setResult(ResponseEntity.ok(
                        new MiniAppPhoneResponse(true, String.valueOf(ev.payload().get("phone")))));
                cleanup.run();
            }
        });
        result.onTimeout(() -> {
            result.setResult(ResponseEntity.ok(new MiniAppPhoneResponse(false, null)));
            cleanup.run();
        });
        result.onError(t -> cleanup.run());
        result.onCompletion(cleanup);
        bus.subscribe(key, listener.get());

        // Re-check AFTER subscribing: a contact saved in between is caught from the DB.
        String late = phoneOf(userService.findByTelegramId(telegramId).orElse(null));
        if (late != null && result.setResult(ResponseEntity.ok(new MiniAppPhoneResponse(true, late)))) {
            cleanup.run();
        }
        return result;
    }

    @ExceptionHandler(MiniAppInitDataException.class)
    public ResponseEntity<Void> onInvalidInitData(MiniAppInitDataException ex) {
        log.debug("Mini App request rejected: {}", ex.getReason()); // never the data itself
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    @ExceptionHandler(MiniAppHttpException.class)
    public ResponseEntity<Map<String, Object>> onMiniAppHttp(MiniAppHttpException ex) {
        return ResponseEntity.status(ex.getStatus()).body(ex.getBody());
    }

    // --- shared helpers (also used by the phone and claim endpoints) ---

    /** A request authenticated by its {@code tma} header, and the bot it belongs to. */
    private record Authed<A extends BaseTelegramUser, B extends BaseAuthSession>(
            MiniAppBot<A, B> bot, MiniAppInitData data) {
        long telegramId() {
            return data.user().telegramId();
        }
    }

    private Authed<U, S> authenticate(HttpServletRequest req, Duration ttl) {
        String header = req.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= TMA_SCHEME.length()
                || !header.regionMatches(true, 0, TMA_SCHEME, 0, TMA_SCHEME.length())
                || !Character.isWhitespace(header.charAt(TMA_SCHEME.length()))) {
            throw new MiniAppInitDataException(Reason.EMPTY);
        }
        MiniAppBot<U, S> bot = bots.resolve(headerBotId(req));
        String initData = header.substring(TMA_SCHEME.length()).trim();
        return new Authed<>(bot, validator.validateInitData(initData, bot.token(), ttl));
    }

    private static Long headerBotId(HttpServletRequest req) {
        String v = req.getHeader(BOT_ID_HEADER);
        if (v == null || v.isBlank()) return null;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new MiniAppInitDataException(Reason.UNKNOWN_BOT);
        }
    }

    /** Upsert from initData; a null {@code phone} keeps the stored one. A BLOCKED user comes back unchanged. */
    private U registerFrom(TelegramUserInfo u, String phone) {
        return userService.register(u.telegramId(), phone, u.firstName(), u.lastName(), u.username(),
                u.languageCode() == null ? "uz" : u.languageCode());
    }

    private static String phoneOf(BaseTelegramUser user) {
        return user == null || isBlank(user.getPhone()) ? null : user.getPhone();
    }

    private boolean acquireWaitSlot(String key) {
        int[] now = new int[1];
        waiters.compute(key, (k, v) -> {
            now[0] = (v == null ? 0 : v) + 1;
            return now[0];
        });
        if (now[0] > properties.getPhoneWaitMaxConcurrent()) {
            releaseWaitSlot(key);
            return false;
        }
        return true;
    }

    private void releaseWaitSlot(String key) {
        waiters.computeIfPresent(key, (k, v) -> v <= 1 ? null : v - 1);
    }

    private static <T> DeferredResult<T> immediate(T value) {
        DeferredResult<T> dr = new DeferredResult<>();
        dr.setResult(value);
        return dr;
    }

    private static TelegramUserInfo infoOf(BaseTelegramUser user) {
        return new TelegramUserInfo(user.getTelegramId(), user.getPhone(), user.getFirstName(),
                user.getLastName(), user.getUsername(), user.getLanguageCode());
    }

    /** Proxy settings belong to this web app, so the primary module's are used for every bot. */
    private String clientIp(HttpServletRequest req) {
        return ClientIps.of(req, bots.primary().module());
    }

    private static boolean isBlocked(BaseTelegramUser user) {
        return user != null && user.getStatus() == BaseTelegramUser.Status.BLOCKED;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static MiniAppHttpException blocked() {
        return new MiniAppHttpException(HttpStatus.FORBIDDEN, Map.of("error", "blocked"));
    }

    private static MiniAppHttpException approveFailed() {
        return new MiniAppHttpException(HttpStatus.BAD_GATEWAY, Map.of("error", "approve_failed"));
    }
}
