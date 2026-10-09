package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession.Status;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.CodeStrikeTracker;
import io.github.dev_abdulhay.telegramauth.flow.ConfirmCodeChallenge;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppClaimRequest;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppClaimResponse;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppConfirmRequest;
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
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * or stopped tenant is {@code 401}. A tenant's token can sign initData for any
 * telegramId while the user table is shared, so a tenant request may create a
 * user or fill a blank phone but never rewrites an existing user.
 */
public abstract class AbstractMiniAppAuthController<U extends BaseTelegramUser, S extends BaseAuthSession> {

    public static final String BOT_ID_HEADER = "X-Telegram-Bot-Id";

    /** {@link AuthContext} attribute holding the id ({@code Long}) of the bot a Mini App sign-in or claim came through. */
    public static final String BOT_USER_ID_ATTRIBUTE = "telegram.botUserId";

    private static final Logger log = LoggerFactory.getLogger(AbstractMiniAppAuthController.class);
    private static final String TMA_SCHEME = "tma";

    protected final AbstractTelegramUserService<U> userService;
    protected final TelegramMiniAppProperties properties;
    protected final MiniAppInitDataValidator validator = new MiniAppInitDataValidator();
    protected final MiniAppBotResolver<U, S> bots;

    /** Open {@code /miniapp/phone/wait} requests per {@code phone:<bot>:<user>} key. */
    private final ConcurrentHashMap<String, Integer> waiters = new ConcurrentHashMap<>();

    private final ClaimRegistry claims = new ClaimRegistry();
    /** One cooldown ladder per bot, separate from the bot chat's own ladder. */
    private final ConcurrentHashMap<Long, CodeStrikeTracker> strikes = new ConcurrentHashMap<>();
    /** Bots already warned that {@code codeConfirmation=OFF} approves claims blind. */
    private final Set<Long> warnedOff = ConcurrentHashMap.newKeySet();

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
        // Not atomic: two first requests for a tenant may both install. The last one
        // wins and both handlers are equivalent, so the race is harmless.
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

        U user = registerFrom(bot, data.user(), null);
        if (isBlocked(user)) {
            throw blocked();
        }
        if (bot.flowOptions().requireContact() && isBlank(user.getPhone())) {
            return new MiniAppSessionResponse("PHONE_REQUIRED", null, false, data.startParam());
        }

        AuthContext ctx = new AuthContext(clientIp(req), req.getHeader(HttpHeaders.USER_AGENT), null, AuthChannel.MINI_APP)
                .setAttribute(BOT_USER_ID_ATTRIBUTE, bot.botUserId());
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
        // a tenant cannot replace a stored phone, so answer with the phone actually on file
        String phone = registerFrom(a.bot(), a.data().user(), contact.phone()).getPhone();
        MiniAppEvents.publishAfterCommit(a.bot().module().getBus(), a.bot().phoneKey(a.telegramId()),
                AuthEvent.phoneLinked(phone));
        return new MiniAppPhoneResponse(true, phone);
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

        // Clamp in seconds before multiplying so a huge timeout cannot overflow, then in
        // milliseconds so a sub-second max is respected. Never 0: that would mean "no timeout".
        long maxMillis = Math.max(1, properties.getPhoneWaitMaxTimeout().toMillis());
        long seconds = Math.min(Math.max(1, timeout), maxMillis / 1000 + 1);
        long millis = Math.min(seconds * 1000, maxMillis);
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

    /**
     * Confirms, from the Mini App, a browser login created by {@code POST /session}
     * and opened through its {@code miniAppLink}. With a code step configured this
     * only moves the session to {@code AWAITING_CODE} — the browser's poll then
     * shows its number and {@code /miniapp/claim/confirm} finishes the login.
     */
    @PostMapping("/miniapp/claim")
    public ResponseEntity<MiniAppClaimResponse> claim(@RequestBody(required = false) MiniAppClaimRequest body,
                                                      HttpServletRequest req) {
        Authed<U, S> a = authenticate(req, properties.getLoginTtl());
        MiniAppBot<U, S> bot = a.bot();
        String token = (body == null) ? null : body.token();
        S session = liveSession(bot, token, Status.PENDING);

        U user = registerFrom(bot, a.data().user(), null);
        if (isBlocked(user)) {
            throw blocked();
        }
        checkCooldown(bot, a.telegramId());
        DefaultAuthFlow.Options options = bot.flowOptions();
        if (options.requireContact() && isBlank(user.getPhone())) {
            throw new MiniAppHttpException(HttpStatus.CONFLICT, Map.of("status", "PHONE_REQUIRED"));
        }

        String hash = bot.sessions().hash(token);
        if (options.codeConfirmation() == CodeConfirmation.OFF) {
            if (warnedOff.add(bot.botUserId())) {
                log.warn("Mini App claim approved with codeConfirmation=OFF for bot {}: the user never sees the "
                        + "browser's IP and user agent before approving, so a phished login link is approved blind. "
                        + "Use BUTTON or TYPED. (logged once per bot)", bot.botUserId());
            }
            approveOrFail(bot, hash, user);
            return ResponseEntity.ok(MiniAppClaimResponse.approved());
        }
        if (!bot.sessions().awaitCode(hash)) {
            throw gone();
        }
        claims.open(hash, a.telegramId(), session.getExpiresAt().toInstant());
        List<Integer> choices = options.codeConfirmation() == CodeConfirmation.BUTTON
                ? challengeFor(bot).choices(hash, options.codeButtons())
                : List.of();
        return ResponseEntity.ok(MiniAppClaimResponse.awaitingCode(
                choices, session.getIpAddress(), session.getUserAgent()));
    }

    /**
     * The number the browser shows. A wrong one burns an attempt; once they run out
     * the browser session is rejected and the user starts cooling down, exactly as
     * in the bot.
     */
    @PostMapping("/miniapp/claim/confirm")
    public ResponseEntity<MiniAppClaimResponse> confirm(@RequestBody(required = false) MiniAppConfirmRequest body,
                                                        HttpServletRequest req) {
        Authed<U, S> a = authenticate(req, properties.getLoginTtl());
        MiniAppBot<U, S> bot = a.bot();
        if (body == null || isBlank(body.token())) {
            throw gone();
        }
        if (body.code() == null) {
            throw new MiniAppHttpException(HttpStatus.BAD_REQUEST, Map.of("error", "code_required"));
        }
        liveSession(bot, body.token(), Status.AWAITING_CODE);
        String hash = bot.sessions().hash(body.token());
        ClaimRegistry.Claim claim = claims.get(hash);
        if (claim == null || claim.telegramId() != a.telegramId()) {
            throw gone();
        }
        U user = userService.findByTelegramId(a.telegramId()).orElseThrow(AbstractMiniAppAuthController::gone);
        if (isBlocked(user)) {
            claims.close(hash);
            bot.sessions().reject(hash);
            throw blocked();
        }
        checkCooldown(bot, a.telegramId());

        // The attempt is reserved BEFORE the code is checked, atomically: concurrent
        // guesses cannot exceed the limit, and only the one that exhausts it strikes.
        DefaultAuthFlow.Options options = bot.flowOptions();
        int max = options.effectiveMaxCodeAttempts();
        int used = claims.reserveAttempt(hash, a.telegramId(), max);
        if (used < 0) {
            throw gone();
        }
        if (challengeFor(bot).check(hash, body.code())) {
            approveOrFail(bot, hash, user);
            claims.close(hash);
            strikesFor(bot).clear(a.telegramId());
            return ResponseEntity.ok(MiniAppClaimResponse.approved());
        }

        log.warn("wrong Mini App confirmation code from telegramId={} ({} of {} attempts used) — possible phishing",
                a.telegramId(), used, max);
        if (max - used > 0) {
            List<Integer> choices = options.codeConfirmation() == CodeConfirmation.BUTTON
                    ? challengeFor(bot).choices(hash, options.codeButtons())
                    : List.of();
            return ResponseEntity.unprocessableEntity().body(MiniAppClaimResponse.wrongCode(max - used, choices));
        }
        boolean rejected = bot.sessions().reject(hash);
        claims.close(hash);
        if (!rejected) {
            throw gone(); // a concurrent right guess approved it first: no strike
        }
        strikesFor(bot).strike(a.telegramId());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(MiniAppClaimResponse.rejected());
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

    /**
     * Upsert from initData; a null {@code phone} keeps the stored one. A BLOCKED user
     * comes back unchanged. Through a tenant bot an existing user is never rewritten:
     * only a blank phone may be filled.
     */
    private U registerFrom(MiniAppBot<U, S> bot, TelegramUserInfo u, String phone) {
        if (bot.botUserId() != bots.primary().botUserId()) {
            U existing = userService.findByTelegramId(u.telegramId()).orElse(null);
            if (existing != null) {
                if (isBlank(phone) || !isBlank(existing.getPhone())) {
                    return existing;
                }
                return userService.register(existing.getTelegramId(), phone, existing.getFirstName(),
                        existing.getLastName(), existing.getUsername(), existing.getLanguageCode());
            }
        }
        return userService.register(u.telegramId(), phone, u.firstName(), u.lastName(), u.username(),
                u.languageCode() == null ? "uz" : u.languageCode());
    }

    /**
     * The session for this token in the wanted status, live and owned by this bot.
     * The explicit bot check matters for the primary module, whose lookup is
     * table-wide when it has no {@code botUserId}.
     */
    private S liveSession(MiniAppBot<U, S> bot, String rawToken, Status wanted) {
        if (isBlank(rawToken)) {
            throw gone();
        }
        return bot.sessions().findByRawToken(rawToken)
                .filter(s -> s.getStatus() == wanted)
                .filter(s -> s.getExpiresAt() != null && s.getExpiresAt().isAfter(OffsetDateTime.now()))
                .filter(s -> s.getBotUserId() == null || s.getBotUserId() == bot.botUserId())
                .orElseThrow(AbstractMiniAppAuthController::gone);
    }

    private void approveOrFail(MiniAppBot<U, S> bot, String hash, U user) {
        boolean ok;
        try {
            ok = bot.sessions().approve(hash, user, AuthChannel.MINI_APP_CLAIM);
        } catch (RuntimeException e) {
            // the session service already logged the handler failure with its stack trace
            log.warn("Mini App claim approve failed for telegramId={}", user.getTelegramId());
            throw approveFailed();
        }
        if (!ok) {
            throw gone();
        }
    }

    private CodeStrikeTracker strikesFor(MiniAppBot<U, S> bot) {
        return strikes.computeIfAbsent(bot.botUserId(), id -> {
            DefaultAuthFlow.Options o = bot.flowOptions();
            return new CodeStrikeTracker(o.codeCooldown(), o.codeCooldownMax(), o.codeCooldownThreshold());
        });
    }

    private void checkCooldown(MiniAppBot<U, S> bot, long telegramId) {
        Duration left = strikesFor(bot).remaining(telegramId);
        if (left != null) {
            throw new MiniAppHttpException(HttpStatus.TOO_MANY_REQUESTS,
                    Map.of("status", "COOLDOWN", "retryAfterSeconds", Math.max(1, left.toSeconds())));
        }
    }

    private static MiniAppHttpException gone() {
        return new MiniAppHttpException(HttpStatus.GONE, Map.of());
    }

    private ConfirmCodeChallenge challengeFor(MiniAppBot<U, S> bot) {
        return new ConfirmCodeChallenge(bot.module().getConfirmCodeGenerator());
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
