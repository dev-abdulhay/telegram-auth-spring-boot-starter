# Mini App Layer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an opt-in Telegram Mini App sign-in layer (initData validation, Mini App REST controller, phone capture outside a login session, browser→Mini App session claim with number matching) to `telegram-auth-spring-boot-starter`, released as 0.6.0.

**Architecture:** A new package `io.github.dev_abdulhay.telegramauth.miniapp` holds a stateless HMAC validator, a bot resolver (primary module + white-label tenants), a standalone contact handler hooked into the bot dispatcher, and an abstract `AbstractMiniAppAuthController<U,S>` the host subclasses exactly like `AbstractTelegramAuthController`. Existing pieces get small, backward-compatible extensions: `AuthChannel` on `AuthContext`, an `approve(..., AuthChannel)` overload, `AuthEvent.Type.PHONE_LINKED`, a standalone-contact SPI and flow-options accessor on `TelegramBotModule`, a shared `ConfirmCodeChallenge` extracted from `DefaultAuthFlow`, `TenantBotRegistry.runningBot(long)`, and `CreateSessionResponse.miniAppLink`.

**Tech Stack:** Java 17 (`maven.compiler.release=17`), Spring Boot 3.3.5 (web, data-jpa provided), Jackson 2.17, JUnit 5 + AssertJ + Spring MockMvc (standalone setup), Maven (no wrapper — use `mvn`).

**Spec:** `docs/superpowers/specs/2026-10-09-mini-app-layer-design.md` (Russian). Executors read both.

## Spec deviations (decided against the real code)

1. **The standalone contact handler never claims the `onContact` slot.** Spec §6.2 has it claim the slot itself when `requireContact=false` and makes a host-claimed slot fail with `IllegalStateException`. With real Spring wiring the order between the host's `DefaultAuthFlow` bean and the Mini App controller is not deterministic. If the handler claimed the slot first, a `DefaultAuthFlow(requireContact=true)` built later would throw. **What we do instead:** `TelegramBotModule` gets a separate, non-claiming SPI field (`setStandaloneContactHandler`/`getStandaloneContactHandler`). `BotUpdateDispatcher` routes a `contact` to the claimed `onContact` handler first, then to the standalone handler, then to `fallback`. `DefaultAuthFlow.onContact` with no pending login forwards to the standalone handler before falling back. The bot sees the same behaviour in both `requireContact` modes, whatever the wiring order. A host that claimed `onContact` itself gets no exception: its handler keeps every contact, and it can forward to `module.getStandaloneContactHandler()` itself (documented in the README).
2. **New `FlowMessages.Key.MINI_APP_CONTACT_SAVED`** ("Number saved — return to the app") instead of reusing `CONTACT_SAVED`. `CONTACT_SAVED` ("Номер получен.") is already sent by the login flow, and changing its text would change bot-flow behaviour. There is no `contact-saved-text` property. Wording is customised by overriding `StandaloneContactHandler#msg` in a subclass returned from `AbstractMiniAppAuthController#contactHandlerFor`.
3. **`AuthEvent.Type.PHONE_LINKED` breaks a host's exhaustive `switch` expression at compile time; a `switch` statement only warns.** Spec §9 promised only a warning. The library's own poll `switch` expression needs a new `case`, and the CHANGELOG says this plainly.
4. **Extra types not named in spec §9:** `MiniAppInitDataException.Reason.UNKNOWN_BOT` (unknown/malformed `botId` → still 401, but logged distinctly), `MiniAppContact` record (result of `validateContact`), `MiniAppHttpException` (status + JSON body for 403/409/410/422/429/502), `ClaimRegistry` (package-private), `MiniAppEvents` (package-private after-commit publish), `web.ClientIps` (public helper extracted from the private `clientIp`), and request/response records in `miniapp.dto`.
5. **Flow options reach the Mini App controller through the module.** `DefaultAuthFlow`'s constructor calls `module.setFlowOptions(options)`, and `TelegramBotModule#getFlowOptions()` returns them, or `null` when no flow is wired. This covers tenant modules too, because the host's `TenantBotFactory` builds each tenant's `DefaultAuthFlow` on that tenant's module. When it is `null`, `MiniAppBot#flowOptions()` falls back to `DefaultAuthFlow.Options.defaults()` (BUTTON code step, no `requireContact`). This adds a `bot → flow` package import (`flow → bot` already exists).
6. **Tenant access is `TenantBotRegistry#runningBot(long)`, not `Optional<TenantBot> tenantFor`.** It returns `Optional<RunningBot<U,S>>` (module + session service). There is no per-tenant user service: `BaseTelegramUser` has no `bot_user_id` and `telegram_id` is unique, so users are global and the controller's single `AbstractTelegramUserService<U>` serves every bot.
7. **Cooldown reuses `CodeStrikeTracker` (already a separate public class), but as its own instance per bot inside the controller.** The bot-chat cooldown ladder and the Mini App ladder are independent. Per-session attempts live in `ClaimRegistry`, keyed by token hash with TTL = session expiry, as the spec says.
8. **A claim is bound to the Telegram user who opened it.** A `confirm` from a different Telegram id, or after a JVM restart dropped the in-memory claim, gets `410` and the user claims again. The spec did not say this; it closes the window where a second account could burn the attempts.
9. **`TelegramMiniAppAutoConfiguration` is unconditional.** It only binds `TelegramMiniAppProperties`, so the controller constructor can fail with a clear "set `telegram.mini-app.enabled=true`" message instead of a `NoSuchBeanDefinitionException`. All behaviour stays gated on `enabled`.
10. **`miniAppLink` is wired through an `@Autowired(required = false)` setter on `AbstractTelegramAuthController`**, so the public constructor stays unchanged. It covers the primary module only; white-label hosts already write their own `/session` controller and call `MiniAppLinks.startAppLink` themselves.
11. **The primary bot's id comes from the token prefix (`<id>:<secret>`) when `module.getBotUserId()` is null**, which is the normal case for a statically configured module. A `botId` equal to that id resolves to the primary module.
12. **`/miniapp/claim` also upserts the user from `initData`.** It needs a `U` to pass to `approve`. The client IP for every Mini App endpoint is computed with the **primary** module's proxy settings, because the proxy chain belongs to this web app, not to the bot.
13. **D12 on `/miniapp/session`:** there is no session row and no transaction around the handler call (the user upsert has already committed in its own transaction). A throwing handler gives `502 {error:"approve_failed"}` and the upsert stays. On `/miniapp/claim[/confirm]` the rollback is real: `approve` is `@Transactional`.

## Global Constraints

- Release `0.5.0` → `0.6.0` (minor, backward compatible); `pom.xml` `<version>0.6.0</version>`.
- Everything is opt-in: `telegram.mini-app.enabled=true`; the `/start <token>` flow does not change.
- One `approveHandler` for every entry point; bot and Mini App hand it the same `TelegramUserInfo`.
- Transport stays long-polling; no webhooks.
- The library issues no tokens of its own; the host's `approveHandler` payload is the app session.
- Never log `initData`, the `Authorization` header or a signed contact — only `telegramId` and `reason`.
- HMAC: `secret = HMAC_SHA256(key="WebAppData", data=botToken)`; `hash = hex(HMAC_SHA256(key=secret, data=data_check_string))`; `data_check_string` = all fields except `hash` (`signature` stays in), sorted by key, `key=value`, joined by `\n`; compare with `MessageDigest.isEqual`.
- `auth_date` ≤ now + 30s (clock skew) and `now - auth_date ≤ ttl`.
- Every invalid initData/contact/unknown bot → `401` with empty body.
- Config defaults: `enabled=false`, `app-name` unset, `login-ttl=1h`, `request-ttl=24h`, `create-user-on-contact=false`, `phone-wait-max-timeout=30s`, `phone-wait-max-concurrent=3`.
- `startapp` alphabet `[A-Za-z0-9_-]`, length 1..512, else `IllegalArgumentException`.
- Bus key namespace for phones: `phone:<botUserId>:<telegramId>`.
- Phone normalisation: strip a leading `+` (as `DefaultAuthFlow` does).
- Commit messages: Conventional Commits; **never** any `Co-Authored-By`, "Generated with", Claude or Anthropic line.
- README + CHANGELOG are updated with the functional change (project `CLAUDE.md`); every README snippet must match real code.
- Code/identifiers in English.

## Review Focus

1. **initData whose user fields contain spaces, `+`, `&`, `=` or Cyrillic** (URL-encoding round trip, with Telegram's `+`-for-space form encoding). It must validate, and the decoded names must reach `TelegramUserInfo` unchanged. Pinned in Task 4.
2. **Leaked `wait` slots.** A wait that ended by event, timeout or error must give back its per-user slot; otherwise the user gets `429` forever until restart. Pinned in Task 9.
3. **A token whose session belongs to a different bot**, claimed through the primary module (whose `botUserId` is null and whose lookup is therefore table-wide), must answer `410`, not approve. Pinned in Task 10.
4. **Malformed `X-Telegram-Bot-Id` (non-numeric) or a wrong-cased / multi-space `Authorization` scheme** (`TMA  <data>`). The first must give `401`, never `500`; the second must be accepted. Pinned in Task 8.
5. **A `confirm` from a Telegram account other than the claimer, or for a claim the JVM no longer holds**, must give `410` and never approve. Pinned in Task 10.

---

## File Structure

New (main, base `src/main/java/io/github/dev_abdulhay/telegramauth/`):

| File | Responsibility |
|---|---|
| `api/dto/AuthChannel.java` | Enum `BOT`, `MINI_APP`, `MINI_APP_CLAIM` |
| `flow/ConfirmCodeChallenge.java` | Code for a token hash, decoy choices, guess check — shared by bot and Mini App |
| `web/ClientIps.java` | Public client-IP helper (wraps existing `forwardedFor`) |
| `miniapp/MiniAppInitDataException.java` | 401 cause with `Reason` |
| `miniapp/MiniAppInitData.java` | Validated initData record |
| `miniapp/MiniAppContact.java` | Validated signed-contact record |
| `miniapp/MiniAppInitDataValidator.java` | Stateless HMAC verify + parse |
| `miniapp/MiniAppLinks.java` | `startAppLink(...)` |
| `miniapp/TelegramMiniAppProperties.java` | `telegram.mini-app.*` |
| `miniapp/TelegramMiniAppAutoConfiguration.java` | Binds the properties |
| `miniapp/MiniAppBot.java` | Resolved bot record + `idOf`, `phoneKey`, `flowOptions` |
| `miniapp/MiniAppBotResolver.java` | Primary module / tenant by `botId` |
| `miniapp/MiniAppEvents.java` | Package-private after-commit publish |
| `miniapp/StandaloneContactHandler.java` | Contact with no login in progress → phone + `PHONE_LINKED` |
| `miniapp/MiniAppHttpException.java` | Status + JSON body → handled in controller |
| `miniapp/ClaimRegistry.java` | Package-private per-token claim/attempt store |
| `miniapp/AbstractMiniAppAuthController.java` | REST surface `/miniapp/*` |
| `miniapp/dto/*.java` | Request/response records |

Modified: `api/dto/AuthContext.java`, `service/AbstractSessionService.java`, `service/AuthEvent.java`, `web/AbstractTelegramAuthController.java`, `web/dto/CreateSessionResponse.java`, `bot/TelegramBotModule.java`, `bot/BotUpdateDispatcher.java`, `flow/DefaultAuthFlow.java`, `flow/FlowMessages.java`, `whitelabel/TenantBotRegistry.java`, `src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`, `README.md`, `CHANGELOG.md`, `pom.xml`.

Tests: `src/test/java/com/example/demo/` (uses the existing public `DemoUser`, `DemoSession`, `DemoUserService`, `DemoSessionService`, `StubUserRepo`, `StubSessionRepo`) and a new test package `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/`. Mini App controller tests live in the `miniapp` test package on purpose. `DemoApp` component-scans `com.example.demo`, so a test `@RestController` placed there would be picked up by every `@SpringBootTest`.

**Build notes:** run from the repo root. Single tests: `mvn -q test -Dtest=ClassName`. If you see odd compile errors from stale classes, run `mvn -q clean` first. The final task runs `mvn -q clean test`.

---

### Task 1: AuthChannel, approve overload, PHONE_LINKED event

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/api/dto/AuthChannel.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/api/dto/AuthContext.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/service/AbstractSessionService.java:165-211`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/service/AuthEvent.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/web/AbstractTelegramAuthController.java:119-127`
- Test: `src/test/java/com/example/demo/AuthChannelTest.java`

**Interfaces:**
- Consumes: none.
- Produces:
  - `enum AuthChannel { BOT, MINI_APP, MINI_APP_CLAIM }` (package `io.github.dev_abdulhay.telegramauth.api.dto`)
  - `AuthContext(String ipAddress, String userAgent, String hostRef, AuthChannel channel)`; `AuthChannel getChannel()` (null channel → `BOT`; old 2-/3-arg constructors → `BOT`)
  - `AbstractSessionService#approve(String tokenHash, U user, AuthChannel channel)` `@Transactional`, returns `boolean`; `approve(String, U)` delegates with `BOT`
  - `AuthEvent.Type.PHONE_LINKED`; `static AuthEvent phoneLinked(String phone)` → payload `{"phone": phone}` (phone must be non-null)

- [ ] **Step 1: Write the failing test**

```java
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
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -q test -Dtest=AuthChannelTest`
Expected: compilation FAILURE — `cannot find symbol: class AuthChannel`.

- [ ] **Step 3: Implement**

Create `api/dto/AuthChannel.java`:

```java
package io.github.dev_abdulhay.telegramauth.api.dto;

/**
 * Which entry point produced an approval, so one approve handler can tell them
 * apart when it needs to (for example to skip a cart merge on a plain Mini App
 * sign-in).
 */
public enum AuthChannel {
    /** Login confirmed inside the bot chat ({@code /start <token>}). */
    BOT,
    /** Sign-in from inside the Mini App itself ({@code POST /miniapp/session}). */
    MINI_APP,
    /** A browser session confirmed from the Mini App ({@code POST /miniapp/claim}). */
    MINI_APP_CLAIM
}
```

In `AuthContext.java` add the field, the 4-arg constructor and the getter, and route the 3-arg constructor through it:

```java
    private final String hostRef;
    private final AuthChannel channel;
    private final Map<String, Object> attributes = new HashMap<>();

    public AuthContext(String ipAddress, String userAgent) {
        this(ipAddress, userAgent, null);
    }

    public AuthContext(String ipAddress, String userAgent, String hostRef) {
        this(ipAddress, userAgent, hostRef, AuthChannel.BOT);
    }

    /** @param channel entry point of this approval; {@code null} means {@link AuthChannel#BOT} */
    public AuthContext(String ipAddress, String userAgent, String hostRef, AuthChannel channel) {
        this.ipAddress = ipAddress;
        this.userAgent = userAgent;
        this.hostRef = hostRef;
        this.channel = (channel != null) ? channel : AuthChannel.BOT;
    }

    /** Which entry point produced this approval. Never {@code null}. */
    public AuthChannel getChannel() {
        return channel;
    }
```

(Keep the existing getters, `getAttributes` and `setAttribute`. Update the class Javadoc's first sentence to mention the channel.)

In `AbstractSessionService.java` add the import `io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel`. Replace the current `approve(String tokenHash, U user)` method (Javadoc + body, lines 165-211) with:

```java
    /**
     * {@link #approve(String, BaseTelegramUser, AuthChannel)} for the bot chat —
     * the pre-0.6.0 entry point. Overriding this method does <b>not</b> affect
     * Mini App approvals; override the three-argument overload for that.
     */
    @Transactional
    public boolean approve(String tokenHash, U user) {
        return approve(tokenHash, user, AuthChannel.BOT);
    }

    /**
     * Approves a PENDING, non-expired session. The row is locked for the
     * transition so concurrent approve/reject calls serialize instead of
     * double-firing the host handler.
     *
     * <p>Accepts both {@code PENDING} and {@code AWAITING_CODE}. Ordering the
     * confirmation steps is the flow's job, not this layer's: a host calling
     * {@code approve} directly bypasses the confirmation-code step by design.
     *
     * @param channel reported to the approve handler as {@link AuthContext#getChannel()}
     * @return {@code true} if the session was approved; {@code false} if it was
     *         missing, already terminal, or expired
     */
    @Transactional
    public boolean approve(String tokenHash, U user, AuthChannel channel) {
        S s = lockedByTokenHash(tokenHash).orElse(null);
        if (s == null || !LIVE_STATUSES.contains(s.getStatus())) {
            log.debug("approve: session not found or no longer live");
            return false;
        }
        if (s.getExpiresAt().isBefore(OffsetDateTime.now())) {
            s.setStatus(Status.EXPIRED);
            sessionRepo.save(s);
            publishAfterCommit(tokenHash, AuthEvent.expired());
            return false;
        }

        AuthContext ctx = new AuthContext(s.getIpAddress(), s.getUserAgent(), s.getHostRef(), channel);
        TelegramUserInfo info = new TelegramUserInfo(
                user.getTelegramId(), user.getPhone(), user.getFirstName(),
                user.getLastName(), user.getUsername(), user.getLanguageCode());

        AuthApproveResult result;
        try {
            result = module.getApproveHandler().onApprove(info, ctx);
        } catch (RuntimeException e) {
            log.error("host approve handler threw", e);
            throw e;
        }

        s.setStatus(Status.APPROVED);
        s.setApprovedAt(OffsetDateTime.now());
        s.setTelegramUserId(user.getId());
        s.setApprovePayload(serializePayload(result.payload()));
        sessionRepo.save(s);
        publishAfterCommit(tokenHash, AuthEvent.approved(result.payload()));
        return true;
    }
```

Also fix the `{@link #approve(String, BaseTelegramUser)}` reference in the `awaitCode` Javadoc. It still resolves, so leave it as is.

In `AuthEvent.java`:

```java
    public enum Type { AWAITING_CODE, APPROVED, REJECTED, EXPIRED, PHONE_LINKED }
```

and add after `expired()`:

```java
    /**
     * A phone number was linked to a Telegram user outside any login session
     * (Mini App layer). Published on {@code phone:<botUserId>:<telegramId>} keys,
     * never on a session's token hash.
     *
     * @param phone normalised phone, without a leading {@code +}; must not be {@code null}
     */
    public static AuthEvent phoneLinked(String phone) {
        return new AuthEvent(Type.PHONE_LINKED, Map.of("phone", phone));
    }
```

Update the record Javadoc: "`AWAITING_CODE` and `PHONE_LINKED` are the non-terminal types; `PHONE_LINKED` is not a session transition at all."

In `AbstractTelegramAuthController.poll` the `switch (ev.type())` is a switch *expression* and must stay exhaustive. Add after the `AWAITING_CODE` case:

```java
                // never published on a token-hash key; listed only to keep the switch exhaustive
                case PHONE_LINKED -> ResponseEntity.noContent().build();
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='AuthChannelTest,SessionServiceTest,ControllerFlowTest'`
Expected: PASS (all).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/api/dto/AuthChannel.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/api/dto/AuthContext.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/service/AbstractSessionService.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/service/AuthEvent.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/web/AbstractTelegramAuthController.java \
  src/test/java/com/example/demo/AuthChannelTest.java
git commit -m "feat(auth): report the approval channel and add a PHONE_LINKED event"
```

---

### Task 2: Extract ConfirmCodeChallenge; publish flow options on the module

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/flow/ConfirmCodeChallenge.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/flow/DefaultAuthFlow.java` (constructor ~250-273, `sendCodePrompt` ~595-605, `handleGuess` ~630, `codeChoices` ~670-680, imports)
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/bot/TelegramBotModule.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/flow/ConfirmCodeChallengeTest.java`
- Test: `src/test/java/com/example/demo/FlowOptionsOnModuleTest.java`

**Interfaces:**
- Consumes: `ConfirmCodeGenerator#codeFor(String)`; `ConfirmCode.of(String)`.
- Produces:
  - `public final class ConfirmCodeChallenge` (package `...flow`): `ConfirmCodeChallenge(ConfirmCodeGenerator generator)`; `int codeFor(String tokenHash)`; `boolean check(String tokenHash, int guess)`; `List<Integer> choices(String tokenHash, int count)`; `static List<Integer> choices(int realCode, int count)`. The list holds `realCode` exactly once plus distinct decoys in `0..99`, shuffled.
  - `TelegramBotModule#setFlowOptions(DefaultAuthFlow.Options)` / `DefaultAuthFlow.Options getFlowOptions()` (null when no `DefaultAuthFlow` is wired).
  - `DefaultAuthFlow` constructor calls `module.setFlowOptions(options)`; `protected List<Integer> codeChoices(int, int)` stays as an override point and delegates to `ConfirmCodeChallenge.choices`.

- [ ] **Step 1: Write the failing tests**

`src/test/java/io/github/dev_abdulhay/telegramauth/flow/ConfirmCodeChallengeTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.flow;

import io.github.dev_abdulhay.telegramauth.security.ConfirmCode;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ConfirmCodeChallengeTest {

    @Test
    void choicesHoldTheRealCodeExactlyOnceAmongDistinctDecoys() {
        for (int i = 0; i < 200; i++) {
            List<Integer> c = ConfirmCodeChallenge.choices(42, 5);
            assertThat(c).hasSize(5);
            assertThat(Collections.frequency(c, 42)).isEqualTo(1);
            assertThat(new HashSet<>(c)).hasSize(5);
            assertThat(c).allMatch(n -> n >= 0 && n <= 99);
        }
    }

    @Test
    void checkComparesAgainstTheGenerator() {
        ConfirmCodeChallenge ch = new ConfirmCodeChallenge(hash -> 7);
        assertThat(ch.codeFor("any")).isEqualTo(7);
        assertThat(ch.check("any", 7)).isTrue();
        assertThat(ch.check("any", 8)).isFalse();
        assertThat(ch.choices("any", 3)).hasSize(3).contains(7);
    }

    @Test
    void defaultGeneratorAgreesWithConfirmCode() {
        String hash = new TokenGenerator().hash("some-raw-token");
        assertThat(new ConfirmCodeChallenge(new ConfirmCode()).codeFor(hash)).isEqualTo(ConfirmCode.of(hash));
    }
}
```

`src/test/java/com/example/demo/FlowOptionsOnModuleTest.java`:

```java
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
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest='ConfirmCodeChallengeTest,FlowOptionsOnModuleTest'`
Expected: compilation FAILURE — `cannot find symbol: class ConfirmCodeChallenge` / `getFlowOptions()`.

- [ ] **Step 3: Implement**

Create `flow/ConfirmCodeChallenge.java`:

```java
package io.github.dev_abdulhay.telegramauth.flow;

import io.github.dev_abdulhay.telegramauth.security.ConfirmCodeGenerator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The number-matching check shared by the bot flow and the Mini App: the code a
 * session's browser shows, the candidate numbers offered to the user, and the
 * comparison. Keeping it in one place is what stops the two entry points from
 * drifting apart.
 */
public final class ConfirmCodeChallenge {

    private final ConfirmCodeGenerator generator;

    public ConfirmCodeChallenge(ConfirmCodeGenerator generator) {
        this.generator = Objects.requireNonNull(generator, "generator");
    }

    public int codeFor(String tokenHash) {
        return generator.codeFor(tokenHash);
    }

    public boolean check(String tokenHash, int guess) {
        return guess == generator.codeFor(tokenHash);
    }

    public List<Integer> choices(String tokenHash, int count) {
        return choices(codeFor(tokenHash), count);
    }

    /**
     * The real code plus distinct decoys, shuffled. Cryptographic randomness is
     * pointless here — an attacker can compute the real code from the link either
     * way; what matters is that the set contains it exactly once so a correct pick
     * proves nothing but having read the browser.
     */
    public static List<Integer> choices(int realCode, int count) {
        LinkedHashSet<Integer> choices = new LinkedHashSet<>();
        choices.add(realCode);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        while (choices.size() < count) {
            choices.add(rnd.nextInt(100));
        }
        List<Integer> shuffled = new ArrayList<>(choices);
        Collections.shuffle(shuffled, rnd);
        return shuffled;
    }
}
```

In `TelegramBotModule.java` add the import `io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow`, a field next to the other volatile fields:

```java
    private volatile DefaultAuthFlow.Options flowOptions;
```

and, after `getManagedBotHandler()`:

```java
    /**
     * Records the options of the {@link DefaultAuthFlow} wired to this module.
     * Called by the flow's constructor; read by the Mini App layer so it applies
     * the same {@code requireContact} / {@code codeConfirmation} rules as the bot.
     */
    public void setFlowOptions(DefaultAuthFlow.Options options) { this.flowOptions = options; }

    /** Options of the wired {@link DefaultAuthFlow}, or {@code null} when none is wired. */
    public DefaultAuthFlow.Options getFlowOptions() { return flowOptions; }
```

In `DefaultAuthFlow.java`:
- add a field `private final ConfirmCodeChallenge challenge;`
- in the 4-arg constructor, right after `this.options = options;`:

```java
        this.challenge = new ConfirmCodeChallenge(module.getConfirmCodeGenerator());
        module.setFlowOptions(options);
```

- in `sendCodePrompt`, replace `int realCode = module.getConfirmCodeGenerator().codeFor(sessionService.hash(rawToken));` with `int realCode = challenge.codeFor(sessionService.hash(rawToken));`
- in `handleGuess`, replace `if (guess == module.getConfirmCodeGenerator().codeFor(hash)) {` with `if (challenge.check(hash, guess)) {`
- replace the body of `codeChoices` (keep its Javadoc and `protected` signature) with `return ConfirmCodeChallenge.choices(realCode, count);`
- remove the now-unused imports `java.util.Collections`, `java.util.LinkedHashSet`, `java.util.concurrent.ThreadLocalRandom` (`ArrayList` is still used by `codeKeyboard`).

- [ ] **Step 4: Run tests to verify they pass (including every existing flow test)**

Run: `mvn -q test -Dtest='ConfirmCodeChallengeTest,FlowOptionsOnModuleTest,CodeConfirmationFlowTest,DefaultAuthFlowOptionsTest,DefaultAuthFlowTest,FlowOptionsBindingTest'`
Expected: PASS (all).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/flow/ConfirmCodeChallenge.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/flow/DefaultAuthFlow.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/bot/TelegramBotModule.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/flow/ConfirmCodeChallengeTest.java \
  src/test/java/com/example/demo/FlowOptionsOnModuleTest.java
git commit -m "refactor(flow): extract ConfirmCodeChallenge and expose flow options on the module"
```

---

### Task 3: Standalone-contact SPI on the module, dispatcher routing, flow delegation

**Files:**
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/bot/TelegramBotModule.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/bot/BotUpdateDispatcher.java:110-114`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/flow/DefaultAuthFlow.java:328-333` (`onContact` no-pending branch)
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/flow/FlowMessages.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/bot/BotUpdateDispatcherTest.java` (add tests)
- Test: `src/test/java/com/example/demo/StandaloneContactRoutingTest.java`

**Interfaces:**
- Consumes: Task 2 module changes.
- Produces:
  - `TelegramBotModule#setStandaloneContactHandler(Consumer<JsonNode>)`, `Consumer<JsonNode> getStandaloneContactHandler()`. Not slot-guarded; the last call wins.
  - Dispatcher order for a `contact` message: `getContactHandler()` → `getStandaloneContactHandler()` → `getFallback()`.
  - `DefaultAuthFlow.onContact` with no pending login: standalone handler if set, else fallback.
  - `FlowMessages.Key.MINI_APP_CONTACT_SAVED` (uz/ru/en).

- [ ] **Step 1: Write the failing tests**

Append to `BotUpdateDispatcherTest` (same file, same class):

```java
    @Test
    void contactWithNoClaimedSlotGoesToTheStandaloneHandlerBeforeTheFallback() {
        TelegramBotModule m = module();
        AtomicReference<JsonNode> standalone = new AtomicReference<>();
        AtomicReference<JsonNode> fb = new AtomicReference<>();
        m.setStandaloneContactHandler(standalone::set);
        m.fallback(fb::set);
        BotUpdateDispatcher d = new BotUpdateDispatcher(m);

        String json = "{\"ok\":true,\"result\":[{\"update_id\":9,"
                + "\"message\":{\"chat\":{\"id\":5},\"contact\":{\"user_id\":5,\"phone_number\":\"+998\"}}}]}";
        assertThat(d.dispatch(json)).isEqualTo(9);
        assertThat(standalone.get()).isNotNull();
        assertThat(fb.get()).isNull();
    }

    @Test
    void aClaimedContactSlotStillWinsOverTheStandaloneHandler() {
        TelegramBotModule m = module();
        AtomicReference<JsonNode> claimed = new AtomicReference<>();
        AtomicReference<JsonNode> standalone = new AtomicReference<>();
        m.onContact(claimed::set);
        m.setStandaloneContactHandler(standalone::set);
        BotUpdateDispatcher d = new BotUpdateDispatcher(m);

        String json = "{\"ok\":true,\"result\":[{\"update_id\":10,"
                + "\"message\":{\"chat\":{\"id\":5},\"contact\":{\"user_id\":5,\"phone_number\":\"+998\"}}}]}";
        d.dispatch(json);
        assertThat(claimed.get()).isNotNull();
        assertThat(standalone.get()).isNull();
    }
```

`src/test/java/com/example/demo/StandaloneContactRoutingTest.java`:

```java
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
        assertThat(FlowMessages.text(FlowMessages.Key.MINI_APP_CONTACT_SAVED, "ru"))
                .isEqualTo("Номер сохранён. Вернитесь в приложение.");
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest='BotUpdateDispatcherTest,StandaloneContactRoutingTest'`
Expected: compilation FAILURE — `cannot find symbol: method setStandaloneContactHandler`.

- [ ] **Step 3: Implement**

`TelegramBotModule.java` — new field next to `contactHandler`:

```java
    private volatile Consumer<JsonNode> standaloneContactHandler;
```

and after `getFlowOptions()`:

```java
    /**
     * SPI for the Mini App layer: receives {@code contact} messages that arrive
     * with no login in progress. Deliberately <b>not</b> a slot claim — the
     * dispatcher tries the claimed {@link #onContact(Consumer)} handler first, and
     * {@code DefaultAuthFlow} forwards contacts it does not own here before its
     * fallback, so wiring order between the flow and the Mini App layer never
     * matters. A host that claimed {@code onContact} itself keeps every contact and
     * may forward to {@link #getStandaloneContactHandler()} on its own.
     * The last registration wins.
     */
    public void setStandaloneContactHandler(Consumer<JsonNode> handler) { this.standaloneContactHandler = handler; }

    public Consumer<JsonNode> getStandaloneContactHandler() { return standaloneContactHandler; }
```

`BotUpdateDispatcher.route` — replace the contact block with:

```java
        if (message.has("contact")) {
            Consumer<JsonNode> handler = module.getContactHandler();
            if (handler == null) {
                handler = module.getStandaloneContactHandler();
            }
            invoke(handler != null ? handler : module.getFallback(), update);
            return;
        }
```

Update the class Javadoc sentence "then the {@code contact} handler" to "then the {@code contact} handler (or, when none is claimed, the module's standalone contact handler)".

`DefaultAuthFlow.onContact` — replace the `if (pending == null) { ... }` block with:

```java
        if (pending == null) {
            Consumer<JsonNode> standalone = module.getStandaloneContactHandler();
            if (standalone != null) {
                log.debug("contact with no login in progress, userId={} — passing to the standalone contact handler", userId);
                standalone.accept(update);
            } else {
                log.debug("contact with no login in progress, userId={} — passing to fallback", userId);
                delegateToFallback(update);
            }
            return;
        }
```

`FlowMessages.java` — add the key at the end of the enum (after `INTENT_ALREADY_DONE`, keep a comma after it):

```java
        INTENT_ALREADY_DONE,
        /** Sent by the Mini App layer when a contact arrives with no login in progress. */
        MINI_APP_CONTACT_SAVED
```

and the entry at the end of `TEXTS` (turn the last `)));` of `INTENT_ALREADY_DONE` into `)),`):

```java
            Map.entry(Key.MINI_APP_CONTACT_SAVED, Map.of(
                    "uz", "Raqamingiz saqlandi. Ilovaga qayting.",
                    "ru", "Номер сохранён. Вернитесь в приложение.",
                    "en", "Your number is saved. Return to the app.")));
```

Update the `FlowMessages` class Javadoc to mention `io.github.dev_abdulhay.telegramauth.miniapp.StandaloneContactHandler` as a third user.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='BotUpdateDispatcherTest,StandaloneContactRoutingTest,FlowMessagesTest,DefaultAuthFlowOptionsTest'`
Expected: PASS (all).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/bot/TelegramBotModule.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/bot/BotUpdateDispatcher.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/flow/DefaultAuthFlow.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/flow/FlowMessages.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/bot/BotUpdateDispatcherTest.java \
  src/test/java/com/example/demo/StandaloneContactRoutingTest.java
git commit -m "feat(bot): route contacts with no login in progress to a standalone handler"
```

---

### Task 4: MiniAppInitDataValidator

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataException.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitData.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppContact.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataValidator.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/TestInitData.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataValidatorTest.java`

**Interfaces:**
- Consumes: `TelegramUserInfo(Long telegramId, String phone, String firstName, String lastName, String username, String languageCode)`.
- Produces:
  - `MiniAppInitDataException extends RuntimeException`, `enum Reason { EMPTY, MALFORMED, BAD_HASH, EXPIRED, UNKNOWN_BOT }`, `MiniAppInitDataException(Reason)`, `Reason getReason()`
  - `record MiniAppInitData(TelegramUserInfo user, String startParam, Instant authDate, String queryId)`; `user.phone()` is always null
  - `record MiniAppContact(long userId, String phone, String firstName, String lastName)`; phone without a leading `+`
  - `MiniAppInitDataValidator()` (system UTC clock), `MiniAppInitDataValidator(Clock)`; `Map<String,String> verify(String query, String botToken, Duration ttl)` (returns the fields without `hash`); `MiniAppInitData validateInitData(String, String, Duration)`; `MiniAppContact validateContact(String, String, Duration)`; `static final Duration CLOCK_SKEW = 30s`
  - Test helper `TestInitData` (package `...miniapp`, test scope): `TOKEN = "123:ABC"`, `sign(Map<String,String>, String token)`, `initData(long userId, long authDate, String startParam)`, `contact(long userId, String phone, long authDate)`, `contact(long userId, String phone, long authDate, String token)`

- [ ] **Step 1: Write the test helper and failing tests**

`TestInitData.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Signs initData / contact strings the way Telegram does, independently of the validator. */
final class TestInitData {

    static final String TOKEN = "123:ABC";

    private TestInitData() { }

    static String sign(Map<String, String> fields, String botToken) {
        String dataCheck = fields.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("\n"));
        byte[] secret = hmac("WebAppData".getBytes(StandardCharsets.UTF_8), botToken.getBytes(StandardCharsets.UTF_8));
        String hash = HexFormat.of().formatHex(hmac(secret, dataCheck.getBytes(StandardCharsets.UTF_8)));
        String query = fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return query + "&hash=" + hash;
    }

    static String initData(long userId, long authDate, String startParam) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("query_id", "Q1");
        f.put("user", "{\"id\":" + userId + ",\"first_name\":\"Ali\",\"language_code\":\"uz\"}");
        f.put("auth_date", String.valueOf(authDate));
        if (startParam != null) f.put("start_param", startParam);
        return sign(f, TOKEN);
    }

    static String contact(long userId, String phone, long authDate) {
        return contact(userId, phone, authDate, TOKEN);
    }

    static String contact(long userId, String phone, long authDate, String token) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("contact", "{\"user_id\":" + userId + ",\"phone_number\":\"" + phone + "\",\"first_name\":\"Ali\"}");
        f.put("auth_date", String.valueOf(authDate));
        return sign(f, token);
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
```

`MiniAppInitDataValidatorTest.java`. The `KNOWN` fixture below was computed independently (Python `hmac`) for token `123456:TEST-TOKEN` and includes a `signature` field:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MiniAppInitDataValidatorTest {

    private static final String KNOWN_TOKEN = "123456:TEST-TOKEN";
    private static final long KNOWN_AUTH_DATE = 1_700_000_000L;
    private static final String KNOWN_HASH = "5c115a4a07b7f5242fa27954a558d358e320b5d004919c4d7d57ded0ec916f91";
    private static final String KNOWN = "auth_date=1700000000&query_id=AAHdF6IQAAAAAN0XohDhrOrc"
            + "&user=%7B%22id%22%3A42%2C%22first_name%22%3A%22Ali%22%2C%22last_name%22%3A%22Valiyev%22"
            + "%2C%22username%22%3A%22ali%22%2C%22language_code%22%3A%22uz%22%7D"
            + "&start_param=abc_DEF-1&signature=sig123&hash=" + KNOWN_HASH;
    private static final Duration HOUR = Duration.ofHours(1);

    private static MiniAppInitDataValidator at(long epochSecond) {
        return new MiniAppInitDataValidator(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC));
    }

    private static Reason reasonOf(Runnable r) {
        try {
            r.run();
        } catch (MiniAppInitDataException e) {
            return e.getReason();
        }
        throw new AssertionError("expected MiniAppInitDataException");
    }

    @Test
    void knownFixtureValidates() {
        MiniAppInitData d = at(KNOWN_AUTH_DATE + 100).validateInitData(KNOWN, KNOWN_TOKEN, HOUR);
        assertThat(d.user().telegramId()).isEqualTo(42L);
        assertThat(d.user().firstName()).isEqualTo("Ali");
        assertThat(d.user().lastName()).isEqualTo("Valiyev");
        assertThat(d.user().username()).isEqualTo("ali");
        assertThat(d.user().languageCode()).isEqualTo("uz");
        assertThat(d.user().phone()).isNull();
        assertThat(d.startParam()).isEqualTo("abc_DEF-1");
        assertThat(d.queryId()).isEqualTo("AAHdF6IQAAAAAN0XohDhrOrc");
        assertThat(d.authDate()).isEqualTo(Instant.ofEpochSecond(KNOWN_AUTH_DATE));
    }

    @Test
    void signatureFieldTakesPartInTheDataCheckString() {
        String withoutSignature = KNOWN.replace("&signature=sig123", "");
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(withoutSignature, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.BAD_HASH);
    }

    @Test
    void tamperedFieldOrForeignTokenIsBadHash() {
        String tampered = KNOWN.replace("abc_DEF-1", "abc_DEF-2");
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(tampered, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.BAD_HASH);
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(KNOWN, "999:OTHER", HOUR)))
                .isEqualTo(Reason.BAD_HASH);
        String notHex = KNOWN.replace(KNOWN_HASH, "zz");
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(notHex, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.BAD_HASH);
    }

    @Test
    void expiryAndFutureAuthDate() {
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE + 3601).validateInitData(KNOWN, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.EXPIRED);
        at(KNOWN_AUTH_DATE + 3600).validateInitData(KNOWN, KNOWN_TOKEN, HOUR); // exactly ttl is fine
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE - 31).validateInitData(KNOWN, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.EXPIRED);
        at(KNOWN_AUTH_DATE - 29).validateInitData(KNOWN, KNOWN_TOKEN, HOUR); // inside the 30s skew
    }

    @Test
    void emptyMissingHashAndGarbage() {
        MiniAppInitDataValidator v = at(KNOWN_AUTH_DATE);
        assertThat(reasonOf(() -> v.validateInitData("", KNOWN_TOKEN, HOUR))).isEqualTo(Reason.EMPTY);
        assertThat(reasonOf(() -> v.validateInitData(null, KNOWN_TOKEN, HOUR))).isEqualTo(Reason.EMPTY);
        String noHash = KNOWN.substring(0, KNOWN.indexOf("&hash="));
        assertThat(reasonOf(() -> v.validateInitData(noHash, KNOWN_TOKEN, HOUR))).isEqualTo(Reason.MALFORMED);
        assertThat(reasonOf(() -> v.validateInitData("%%%", KNOWN_TOKEN, HOUR))).isEqualTo(Reason.MALFORMED);
        assertThat(reasonOf(() -> v.validateInitData("a=1&a=2&hash=00", KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.MALFORMED);
    }

    @Test
    void namesWithSpacesPlusAmpersandAndCyrillicSurviveTheRoundTrip() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("user", "{\"id\":7,\"first_name\":\"Алишер +1 & co=x\",\"last_name\":\"Ali Vali\"}");
        f.put("auth_date", String.valueOf(KNOWN_AUTH_DATE));
        String signed = TestInitData.sign(f, TestInitData.TOKEN);

        MiniAppInitData d = at(KNOWN_AUTH_DATE).validateInitData(signed, TestInitData.TOKEN, HOUR);
        assertThat(d.user().firstName()).isEqualTo("Алишер +1 & co=x");
        assertThat(d.user().lastName()).isEqualTo("Ali Vali");
        assertThat(d.startParam()).isNull();
    }

    @Test
    void initDataWithoutAUserIsMalformed() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("auth_date", String.valueOf(KNOWN_AUTH_DATE));
        String signed = TestInitData.sign(f, TestInitData.TOKEN);
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(signed, TestInitData.TOKEN, HOUR)))
                .isEqualTo(Reason.MALFORMED);
    }

    @Test
    void signedContactValidatesAndStripsThePlus() {
        String c = TestInitData.contact(42L, "+998901234567", KNOWN_AUTH_DATE);
        MiniAppContact contact = at(KNOWN_AUTH_DATE).validateContact(c, TestInitData.TOKEN, HOUR);
        assertThat(contact.userId()).isEqualTo(42L);
        assertThat(contact.phone()).isEqualTo("998901234567");
        assertThat(contact.firstName()).isEqualTo("Ali");
    }

    @Test
    void contactSignedWithAnotherTokenIsBadHash() {
        String c = TestInitData.contact(42L, "+998901234567", KNOWN_AUTH_DATE, "999:OTHER");
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateContact(c, TestInitData.TOKEN, HOUR)))
                .isEqualTo(Reason.BAD_HASH);
    }

    @Test
    void exceptionMessageNeverContainsTheData() {
        assertThatThrownBy(() -> at(KNOWN_AUTH_DATE).validateInitData(KNOWN, "999:OTHER", HOUR))
                .hasMessageNotContaining("Valiyev").hasMessageNotContaining(KNOWN_HASH);
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -q test -Dtest=MiniAppInitDataValidatorTest`
Expected: compilation FAILURE — `package io.github.dev_abdulhay.telegramauth.miniapp` classes missing.

- [ ] **Step 3: Implement**

`MiniAppInitDataException.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

/**
 * Mini App data that cannot be trusted. Always answered with {@code 401} and an
 * empty body; the {@link Reason} is for logs only and the message never carries
 * the data itself.
 */
public class MiniAppInitDataException extends RuntimeException {

    public enum Reason { EMPTY, MALFORMED, BAD_HASH, EXPIRED, UNKNOWN_BOT }

    private final Reason reason;

    public MiniAppInitDataException(Reason reason) {
        super("Mini App data rejected: " + reason, null, false, false);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}
```

`MiniAppInitData.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;

import java.time.Instant;

/**
 * A validated {@code Telegram.WebApp.initData}. {@code user.phone()} is always
 * {@code null} — initData never carries a phone number.
 *
 * @param startParam the {@code startapp} value the Mini App was opened with, or {@code null}
 * @param queryId    Telegram's {@code query_id}, or {@code null}
 */
public record MiniAppInitData(TelegramUserInfo user, String startParam, Instant authDate, String queryId) {
}
```

`MiniAppContact.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

/**
 * A validated contact from {@code Telegram.WebApp.requestContact}.
 *
 * @param phone normalised, without a leading {@code +}
 */
public record MiniAppContact(long userId, String phone, String firstName, String lastName) {
}
```

`MiniAppInitDataValidator.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;
import io.github.dev_abdulhay.telegramauth.miniapp.MiniAppInitDataException.Reason;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Validates Mini App {@code initData} and signed contacts with Telegram's
 * {@code WebAppData} HMAC scheme. Stateless and thread-safe; the bot token is an
 * argument because one validator serves the primary bot and every tenant bot.
 *
 * <p>Never logs or echoes its input: a valid initData string is a bearer
 * credential for its whole TTL.
 */
public class MiniAppInitDataValidator {

    /** How far {@code auth_date} may run ahead of this server's clock. */
    public static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final byte[] WEB_APP_DATA = "WebAppData".getBytes(StandardCharsets.UTF_8);

    private final Clock clock;

    public MiniAppInitDataValidator() {
        this(Clock.systemUTC());
    }

    public MiniAppInitDataValidator(Clock clock) {
        this.clock = clock;
    }

    /**
     * Checks the signature and age of a Telegram-signed query string.
     *
     * @return every field except {@code hash}, URL-decoded, unmodifiable
     * @throws MiniAppInitDataException with {@code EMPTY}, {@code MALFORMED},
     *         {@code BAD_HASH} or {@code EXPIRED}
     */
    public Map<String, String> verify(String query, String botToken, Duration ttl) {
        if (query == null || query.isBlank()) {
            throw new MiniAppInitDataException(Reason.EMPTY);
        }
        Map<String, String> fields = parse(query);
        String hash = fields.remove("hash");
        if (hash == null || hash.isEmpty()) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
        String dataCheck = fields.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("\n"));
        byte[] secret = hmac(WEB_APP_DATA, botToken.getBytes(StandardCharsets.UTF_8));
        byte[] expected = hmac(secret, dataCheck.getBytes(StandardCharsets.UTF_8));
        byte[] given;
        try {
            given = HexFormat.of().parseHex(hash);
        } catch (IllegalArgumentException e) {
            throw new MiniAppInitDataException(Reason.BAD_HASH);
        }
        if (!MessageDigest.isEqual(expected, given)) {
            throw new MiniAppInitDataException(Reason.BAD_HASH);
        }
        Instant authDate = authDate(fields);
        Instant now = clock.instant();
        if (authDate.isAfter(now.plus(CLOCK_SKEW)) || Duration.between(authDate, now).compareTo(ttl) > 0) {
            throw new MiniAppInitDataException(Reason.EXPIRED);
        }
        return Collections.unmodifiableMap(fields);
    }

    public MiniAppInitData validateInitData(String initData, String botToken, Duration ttl) {
        Map<String, String> f = verify(initData, botToken, ttl);
        JsonNode user = readJson(f.get("user"));
        long id = user.path("id").asLong(0);
        if (id == 0) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
        TelegramUserInfo info = new TelegramUserInfo(id, null,
                text(user, "first_name"), text(user, "last_name"),
                text(user, "username"), text(user, "language_code"));
        return new MiniAppInitData(info, f.get("start_param"), authDate(f), f.get("query_id"));
    }

    public MiniAppContact validateContact(String contact, String botToken, Duration ttl) {
        Map<String, String> f = verify(contact, botToken, ttl);
        JsonNode c = readJson(f.get("contact"));
        long userId = c.path("user_id").asLong(0);
        String phone = c.path("phone_number").asText("");
        if (phone.startsWith("+")) phone = phone.substring(1);
        if (userId == 0 || phone.isBlank()) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
        return new MiniAppContact(userId, phone, text(c, "first_name"), text(c, "last_name"));
    }

    private static Map<String, String> parse(String query) {
        Map<String, String> out = new HashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                throw new MiniAppInitDataException(Reason.MALFORMED);
            }
            String key;
            String value;
            try {
                key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new MiniAppInitDataException(Reason.MALFORMED);
            }
            if (out.put(key, value) != null) {
                throw new MiniAppInitDataException(Reason.MALFORMED);
            }
        }
        return out;
    }

    private static Instant authDate(Map<String, String> fields) {
        try {
            return Instant.ofEpochSecond(Long.parseLong(fields.get("auth_date")));
        } catch (NumberFormatException e) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
    }

    private static JsonNode readJson(String json) {
        if (json == null || json.isBlank()) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                throw new MiniAppInitDataException(Reason.MALFORMED);
            }
            return node;
        } catch (java.io.IOException e) {
            throw new MiniAppInitDataException(Reason.MALFORMED);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v == null || v.isNull()) ? null : v.asText();
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `mvn -q test -Dtest=MiniAppInitDataValidatorTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataException.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitData.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppContact.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataValidator.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/TestInitData.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppInitDataValidatorTest.java
git commit -m "feat(miniapp): validate Mini App initData and signed contacts"
```

---

### Task 5: Properties, auto-configuration, MiniAppLinks, miniAppLink on POST /session

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/TelegramMiniAppProperties.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/TelegramMiniAppAutoConfiguration.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppLinks.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/web/ClientIps.java`
- Modify: `src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/web/dto/CreateSessionResponse.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/web/AbstractTelegramAuthController.java` (`create`, new setter + `miniAppLink`, `clientIp`)
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppLinksTest.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppPropertiesTest.java`
- Test: `src/test/java/com/example/demo/MiniAppLinkOnCreateSessionTest.java`

**Interfaces:**
- Consumes: none from earlier tasks.
- Produces:
  - `TelegramMiniAppProperties` (`@ConfigurationProperties("telegram.mini-app")`) with `isEnabled/setEnabled`, `getAppName/setAppName`, `getLoginTtl/setLoginTtl` (Duration, 1h), `getRequestTtl/setRequestTtl` (24h), `isCreateUserOnContact/setCreateUserOnContact`, `getPhoneWaitMaxTimeout/setPhoneWaitMaxTimeout` (30s), `getPhoneWaitMaxConcurrent/setPhoneWaitMaxConcurrent` (int, 3)
  - `TelegramMiniAppAutoConfiguration` (unconditional, binds the properties)
  - `MiniAppLinks.startAppLink(String botUsername, String appName, String ref)` → `"https://t.me/" + botUsername + "/" + appName + "?startapp=" + ref`; `MiniAppLinks.MAX_START_PARAM = 512`
  - `ClientIps.of(HttpServletRequest, TelegramBotModule)` → client IP string
  - `CreateSessionResponse(String token, String botDeepLink, OffsetDateTime expiresAt, List<String> transports, String miniAppLink)` + the old 4-arg constructor; `miniAppLink` is omitted from JSON when null
  - `AbstractTelegramAuthController#setTelegramMiniAppProperties(TelegramMiniAppProperties)` (`@Autowired(required = false)`), `protected String miniAppLink(String rawToken)`

- [ ] **Step 1: Write the failing tests**

`MiniAppLinksTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MiniAppLinksTest {

    @Test
    void buildsTheStartAppLink() {
        assertThat(MiniAppLinks.startAppLink("shop_bot", "store", "abc_DEF-09"))
                .isEqualTo("https://t.me/shop_bot/store?startapp=abc_DEF-09");
    }

    @Test
    void acceptsExactly512Characters() {
        assertThat(MiniAppLinks.startAppLink("b", "a", "x".repeat(512))).endsWith("x".repeat(512));
    }

    @Test
    void rejectsLengthAndAlphabetViolations() {
        assertThatThrownBy(() -> MiniAppLinks.startAppLink("b", "a", "x".repeat(513)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MiniAppLinks.startAppLink("b", "a", ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MiniAppLinks.startAppLink("b", "a", null))
                .isInstanceOf(IllegalArgumentException.class);
        for (String bad : new String[] {"a+b", "a=b", "a b", "a/b", "ä"}) {
            assertThatThrownBy(() -> MiniAppLinks.startAppLink("b", "a", bad))
                    .as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> MiniAppLinks.startAppLink("b", " ", "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
```

`MiniAppPropertiesTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class MiniAppPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TelegramMiniAppAutoConfiguration.class));

    @Test
    void defaultsMatchTheSpec() {
        runner.run(ctx -> {
            TelegramMiniAppProperties p = ctx.getBean(TelegramMiniAppProperties.class);
            assertThat(p.isEnabled()).isFalse();
            assertThat(p.getAppName()).isNull();
            assertThat(p.getLoginTtl()).isEqualTo(Duration.ofHours(1));
            assertThat(p.getRequestTtl()).isEqualTo(Duration.ofHours(24));
            assertThat(p.isCreateUserOnContact()).isFalse();
            assertThat(p.getPhoneWaitMaxTimeout()).isEqualTo(Duration.ofSeconds(30));
            assertThat(p.getPhoneWaitMaxConcurrent()).isEqualTo(3);
        });
    }

    @Test
    void bindsKebabCaseProperties() {
        runner.withPropertyValues(
                "telegram.mini-app.enabled=true",
                "telegram.mini-app.app-name=store",
                "telegram.mini-app.login-ttl=30m",
                "telegram.mini-app.request-ttl=12h",
                "telegram.mini-app.create-user-on-contact=true",
                "telegram.mini-app.phone-wait-max-timeout=20s",
                "telegram.mini-app.phone-wait-max-concurrent=5").run(ctx -> {
            TelegramMiniAppProperties p = ctx.getBean(TelegramMiniAppProperties.class);
            assertThat(p.isEnabled()).isTrue();
            assertThat(p.getAppName()).isEqualTo("store");
            assertThat(p.getLoginTtl()).isEqualTo(Duration.ofMinutes(30));
            assertThat(p.getRequestTtl()).isEqualTo(Duration.ofHours(12));
            assertThat(p.isCreateUserOnContact()).isTrue();
            assertThat(p.getPhoneWaitMaxTimeout()).isEqualTo(Duration.ofSeconds(20));
            assertThat(p.getPhoneWaitMaxConcurrent()).isEqualTo(5);
        });
    }
}
```

`src/test/java/com/example/demo/MiniAppLinkOnCreateSessionTest.java`:

```java
package com.example.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.miniapp.TelegramMiniAppProperties;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.http.HttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Spec §7 step 1: {@code POST /session} advertises a Mini App link when configured. */
class MiniAppLinkOnCreateSessionTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Exposes the protected hook so the defensive path can be pinned. */
    static class ProbeController extends DemoAuthController {
        ProbeController(DemoSessionService s, TelegramBotModule m) { super(s, m); }
        String linkFor(String raw) { return miniAppLink(raw); }
    }

    private static TelegramBotModule module() {
        return TelegramBotModule.builder("123:ABC", "demo_bot")
                .bot(new TelegramBot(HttpClient.newHttpClient(), "123:ABC") {
                    @Override public void sendMessage(long chatId, String text) { }
                })
                .build();
    }

    private static JsonNode create(TelegramMiniAppProperties props) throws Exception {
        TelegramBotModule m = module();
        DemoAuthController c = new DemoAuthController(
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m), m);
        if (props != null) c.setTelegramMiniAppProperties(props);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(c).build();
        return JSON.readTree(mvc.perform(post("/api/demo-auth/session")).andReturn().getResponse().getContentAsString());
    }

    @Test
    void enabledWithAnAppNameAddsTheLink() throws Exception {
        TelegramMiniAppProperties p = new TelegramMiniAppProperties();
        p.setEnabled(true);
        p.setAppName("store");
        JsonNode body = create(p);
        assertThat(body.get("miniAppLink").asText())
                .isEqualTo("https://t.me/demo_bot/store?startapp=" + body.get("token").asText());
    }

    @Test
    void noPropertiesDisabledOrNoAppNameLeavesTheFieldOut() throws Exception {
        assertThat(create(null).has("miniAppLink")).isFalse();
        TelegramMiniAppProperties disabled = new TelegramMiniAppProperties();
        disabled.setAppName("store");
        assertThat(create(disabled).has("miniAppLink")).isFalse();
        TelegramMiniAppProperties noName = new TelegramMiniAppProperties();
        noName.setEnabled(true);
        assertThat(create(noName).has("miniAppLink")).isFalse();
    }

    @Test
    void aTokenOutsideTheStartAppAlphabetYieldsNoLinkInsteadOfAnError() {
        TelegramBotModule m = module();
        ProbeController c = new ProbeController(
                new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m), m);
        TelegramMiniAppProperties p = new TelegramMiniAppProperties();
        p.setEnabled(true);
        p.setAppName("store");
        c.setTelegramMiniAppProperties(p);
        assertThat(c.linkFor("not=valid")).isNull();
    }
}
```

`DemoAuthController` is `public class` with a public constructor; `ProbeController` is a nested *non*-annotated class, so component scanning ignores it.

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest='MiniAppLinksTest,MiniAppPropertiesTest,MiniAppLinkOnCreateSessionTest'`
Expected: compilation FAILURE — missing `MiniAppLinks`, `TelegramMiniAppProperties`.

- [ ] **Step 3: Implement**

`TelegramMiniAppProperties.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Mini App layer settings ({@code telegram.mini-app.*}). Everything is off until {@code enabled=true}. */
@ConfigurationProperties(prefix = "telegram.mini-app")
public class TelegramMiniAppProperties {

    /** Opt-in switch for the whole Mini App layer. */
    private boolean enabled = false;

    /** Mini App short name from BotFather; without it {@code miniAppLink} is {@code null}. */
    private String appName;

    /** Max age of initData for {@code /miniapp/session} and {@code /miniapp/claim[/confirm]}. */
    private Duration loginTtl = Duration.ofHours(1);

    /** Max age of initData for {@code /miniapp/me}, {@code /miniapp/phone} and {@code /miniapp/phone/wait}. */
    private Duration requestTtl = Duration.ofHours(24);

    /** Create a user from a bot contact even when they never signed in before. */
    private boolean createUserOnContact = false;

    /** Upper bound for {@code /miniapp/phone/wait?timeout=}. */
    private Duration phoneWaitMaxTimeout = Duration.ofSeconds(30);

    /** Concurrent {@code /miniapp/phone/wait} requests allowed per user; more get {@code 429}. */
    private int phoneWaitMaxConcurrent = 3;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getAppName() { return appName; }
    public void setAppName(String appName) { this.appName = appName; }
    public Duration getLoginTtl() { return loginTtl; }
    public void setLoginTtl(Duration loginTtl) { this.loginTtl = loginTtl; }
    public Duration getRequestTtl() { return requestTtl; }
    public void setRequestTtl(Duration requestTtl) { this.requestTtl = requestTtl; }
    public boolean isCreateUserOnContact() { return createUserOnContact; }
    public void setCreateUserOnContact(boolean createUserOnContact) { this.createUserOnContact = createUserOnContact; }
    public Duration getPhoneWaitMaxTimeout() { return phoneWaitMaxTimeout; }
    public void setPhoneWaitMaxTimeout(Duration phoneWaitMaxTimeout) { this.phoneWaitMaxTimeout = phoneWaitMaxTimeout; }
    public int getPhoneWaitMaxConcurrent() { return phoneWaitMaxConcurrent; }
    public void setPhoneWaitMaxConcurrent(int phoneWaitMaxConcurrent) { this.phoneWaitMaxConcurrent = phoneWaitMaxConcurrent; }
}
```

`TelegramMiniAppAutoConfiguration.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * Binds {@code telegram.mini-app.*}. Deliberately unconditional: it registers no
 * behaviour, only the properties bean, so a host's
 * {@link AbstractMiniAppAuthController} can refuse to start with a message that
 * names {@code telegram.mini-app.enabled} instead of failing on a missing bean.
 */
@AutoConfiguration
@EnableConfigurationProperties(TelegramMiniAppProperties.class)
public class TelegramMiniAppAutoConfiguration {
}
```

Append to `src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` (new last line):

```
io.github.dev_abdulhay.telegramauth.miniapp.TelegramMiniAppAutoConfiguration
```

`MiniAppLinks.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

/** Builds {@code t.me} links that open a Mini App with a start parameter. */
public final class MiniAppLinks {

    /** Telegram's limit for the {@code startapp} parameter. */
    public static final int MAX_START_PARAM = 512;

    private MiniAppLinks() {
    }

    /**
     * @param ref the {@code startapp} value — {@code [A-Za-z0-9_-]}, 1..512 characters
     * @throws IllegalArgumentException when any argument is blank or {@code ref}
     *         breaks the alphabet or length limit
     */
    public static String startAppLink(String botUsername, String appName, String ref) {
        if (botUsername == null || botUsername.isBlank()) {
            throw new IllegalArgumentException("botUsername must not be blank");
        }
        if (appName == null || appName.isBlank()) {
            throw new IllegalArgumentException("appName must not be blank");
        }
        if (ref == null || ref.isEmpty() || ref.length() > MAX_START_PARAM) {
            throw new IllegalArgumentException("startapp parameter must be 1.." + MAX_START_PARAM + " characters");
        }
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!allowed) {
                throw new IllegalArgumentException("startapp parameter may only contain A-Z, a-z, 0-9, _ and -");
            }
        }
        return "https://t.me/" + botUsername + "/" + appName + "?startapp=" + ref;
    }
}
```

`web/ClientIps.java`:

```java
package io.github.dev_abdulhay.telegramauth.web;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Client IP for auditing and rate limiting, honouring {@code X-Forwarded-For}
 * only when the module opted in. See
 * {@link AbstractTelegramAuthController#forwardedFor(String, int)} for how
 * trusted hops are counted.
 */
public final class ClientIps {

    private ClientIps() {
    }

    public static String of(HttpServletRequest req, TelegramBotModule module) {
        if (module.isTrustProxyHeaders()) {
            String ip = AbstractTelegramAuthController.forwardedFor(
                    req.getHeader("X-Forwarded-For"), module.getTrustedProxyHops());
            if (ip != null) return ip;
        }
        return req.getRemoteAddr();
    }
}
```

`CreateSessionResponse.java`:

```java
package io.github.dev_abdulhay.telegramauth.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * @param miniAppLink {@code https://t.me/<bot>/<app>?startapp=<token>} when the
 *                    Mini App layer is enabled and {@code app-name} is set;
 *                    otherwise {@code null} and omitted from the JSON
 */
public record CreateSessionResponse(
        String token,
        String botDeepLink,
        OffsetDateTime expiresAt,
        List<String> transports,
        @JsonInclude(JsonInclude.Include.NON_NULL) String miniAppLink
) {
    /** Pre-0.6.0 shape, without a Mini App link. */
    public CreateSessionResponse(String token, String botDeepLink, OffsetDateTime expiresAt, List<String> transports) {
        this(token, botDeepLink, expiresAt, transports, null);
    }
}
```

`AbstractTelegramAuthController.java`:
- add imports `io.github.dev_abdulhay.telegramauth.miniapp.MiniAppLinks`, `io.github.dev_abdulhay.telegramauth.miniapp.TelegramMiniAppProperties`, `org.springframework.beans.factory.annotation.Autowired`
- add the field `private TelegramMiniAppProperties miniApp;` after `module`
- in `create`, change the return to:

```java
        return new CreateSessionResponse(created.rawToken(), deepLink, created.entity().getExpiresAt(),
                List.of("POLL"), miniAppLink(created.rawToken()));
```

- add after `hostRef(...)`:

```java
    /**
     * Injected by Spring when the starter is on the classpath; leaving it unset
     * (plain unit tests, hand-built controllers) simply means no Mini App link.
     */
    @Autowired(required = false)
    public void setTelegramMiniAppProperties(TelegramMiniAppProperties miniApp) {
        this.miniApp = miniApp;
    }

    /**
     * The Mini App link advertised next to the bot deep link, or {@code null} when
     * the Mini App layer is off or has no {@code app-name}. A token outside the
     * {@code startapp} alphabet yields {@code null} rather than failing the whole
     * session creation.
     */
    protected String miniAppLink(String rawToken) {
        if (miniApp == null || !miniApp.isEnabled()
                || miniApp.getAppName() == null || miniApp.getAppName().isBlank()) {
            return null;
        }
        try {
            return MiniAppLinks.startAppLink(module.getUsername(), miniApp.getAppName(), rawToken);
        } catch (IllegalArgumentException e) {
            log.warn("session token does not fit the Mini App startapp alphabet; miniAppLink omitted");
            return null;
        }
    }
```

- replace the body of the private `clientIp(HttpServletRequest req)` with `return ClientIps.of(req, module);` and keep its Javadoc and the static `forwardedFor`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='MiniAppLinksTest,MiniAppPropertiesTest,MiniAppLinkOnCreateSessionTest,ControllerFlowTest,HostRefControllerOverrideTest,ForwardedForTest,AutoConfigWiringTest'`
Expected: PASS (all).

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/TelegramMiniAppProperties.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/TelegramMiniAppAutoConfiguration.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppLinks.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/web/ClientIps.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/web/dto/CreateSessionResponse.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/web/AbstractTelegramAuthController.java \
  src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppLinksTest.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppPropertiesTest.java \
  src/test/java/com/example/demo/MiniAppLinkOnCreateSessionTest.java
git commit -m "feat(miniapp): add telegram.mini-app properties and advertise a Mini App link on POST /session"
```

---

### Task 6: MiniAppBot, MiniAppBotResolver, TenantBotRegistry.runningBot

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBot.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBotResolver.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/whitelabel/TenantBotRegistry.java` (add after `sessionServiceFor`)
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/whitelabel/TenantBotRegistryTest.java` (add a test)
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBotResolverTest.java`

**Interfaces:**
- Consumes: `MiniAppInitDataException(Reason.UNKNOWN_BOT)` (Task 4), `TelegramBotModule#getFlowOptions()` (Task 2), `RunningBot<U,S>(TelegramBotModule module, AbstractSessionService<U,S> sessionService)`.
- Produces:
  - `record MiniAppBot<U extends BaseTelegramUser, S extends BaseAuthSession>(long botUserId, String token, AbstractSessionService<U,S> sessions, AbstractTelegramUserService<U> users, TelegramBotModule module)` with `static long idOf(TelegramBotModule)`, `static String phoneKey(long botUserId, long telegramId)` → `"phone:" + botUserId + ":" + telegramId`, `String phoneKey(long telegramId)`, `DefaultAuthFlow.Options flowOptions()` (module options or `Options.defaults()`)
  - `MiniAppBotResolver<U,S>(AbstractSessionService<U,S> sessions, AbstractTelegramUserService<U> users, TelegramBotModule module, LongFunction<Optional<RunningBot<U,S>>> tenants /* nullable */, Consumer<TelegramBotModule> onResolve /* nullable */)`; `MiniAppBot<U,S> primary()`; `MiniAppBot<U,S> resolve(Long botId)` (null or primary id → primary; unknown → `MiniAppInitDataException(UNKNOWN_BOT)`). `onResolve` runs for the primary module in the constructor and for every resolved tenant module.
  - `TenantBotRegistry#runningBot(long botUserId)` → `Optional<RunningBot<U,S>>`

- [ ] **Step 1: Write the failing tests**

Add to `TenantBotRegistryTest` (same class; uses its existing `storedBot` / `registry` helpers):

```java
    @Test
    void runningBotExposesTheTenantModuleAndService() {
        ManagedBot b = storedBot(555L, "555:CHILD");
        TenantBotRegistry<DemoU, DemoS> registry = registry(null);
        try {
            registry.start(b);

            assertThat(registry.runningBot(555L)).hasValueSatisfying(rb -> {
                assertThat(rb.module().getBotToken()).isEqualTo("555:CHILD");
                assertThat(rb.sessionService()).isSameAs(registry.sessionServiceFor(555L).orElseThrow());
            });
            assertThat(registry.runningBot(556L)).isEmpty();
        } finally {
            registry.stopAll();
        }
    }
```

`MiniAppBotResolverTest.java`:

```java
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
```

Check before running: `DemoUser`, `DemoSession`, `DemoSessionService`, `DemoUserService`, `StubUserRepo`, `StubSessionRepo` are all `public` in `com.example.demo`. If `DemoSession` is not public, make it `public class` (test-only change).

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest='MiniAppBotResolverTest,TenantBotRegistryTest'`
Expected: compilation FAILURE — missing `MiniAppBot`, `runningBot`.

- [ ] **Step 3: Implement**

`TenantBotRegistry.java`, after `sessionServiceFor`:

```java
    /**
     * The tenant's module and session service, or empty when it is not running.
     * Same visibility rules as {@link #sessionServiceFor}; the Mini App layer needs
     * the module too, for the bot token that signs a tenant's initData.
     */
    public Optional<RunningBot<U, S>> runningBot(long botUserId) {
        Slot<U, S> slot = running.get(botUserId);
        Entry<U, S> entry = slot == null ? null : slot.entry;
        return entry == null ? Optional.empty() : Optional.of(entry.bot());
    }
```

`MiniAppBot.java`:

```java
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
```

`MiniAppBotResolver.java`:

```java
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

    /** @throws MiniAppInitDataException with {@code UNKNOWN_BOT} for an id that is not running */
    public MiniAppBot<U, S> resolve(Long botId) {
        if (botId == null || botId == primary.botUserId()) {
            return primary;
        }
        RunningBot<U, S> rb = tenants.apply(botId)
                .orElseThrow(() -> new MiniAppInitDataException(Reason.UNKNOWN_BOT));
        onResolve.accept(rb.module());
        return new MiniAppBot<>(botId, rb.module().getBotToken(), rb.sessionService(), users, rb.module());
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='MiniAppBotResolverTest,TenantBotRegistryTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBot.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBotResolver.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/whitelabel/TenantBotRegistry.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/whitelabel/TenantBotRegistryTest.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppBotResolverTest.java
git commit -m "feat(miniapp): resolve the primary or a tenant bot for Mini App requests"
```

---

### Task 7: StandaloneContactHandler

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppEvents.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/StandaloneContactHandler.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/RecordingBot.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/StandaloneContactHandlerTest.java`

**Interfaces:**
- Consumes: `MiniAppBot.idOf(TelegramBotModule)`, `MiniAppBot.phoneKey(long, long)` (Task 6); `AuthEvent.phoneLinked(String)` (Task 1); `TelegramBotModule#setStandaloneContactHandler` (Task 3); `FlowMessages.Key.MINI_APP_CONTACT_SAVED`, `CONTACT_NOT_OWN`.
- Produces:
  - `final class MiniAppEvents` (package-private): `static void publishAfterCommit(AuthEventBus bus, String key, AuthEvent event)`
  - `public class StandaloneContactHandler<U extends BaseTelegramUser> implements Consumer<JsonNode>`: `StandaloneContactHandler(TelegramBotModule module, AbstractTelegramUserService<U> users, boolean createUserOnContact)`; `StandaloneContactHandler<U> install()` (sets itself as the module's standalone handler, returns `this`); `void accept(JsonNode update)`; `protected String msg(FlowMessages.Key key, String lang)`
  - Test helper `RecordingBot` (test, package `...miniapp`): `record Sent(long chatId, String text, String markup)`, `List<Sent> sent`

- [ ] **Step 1: Write the test helper and failing tests**

`RecordingBot.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBot;

import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Captures outgoing bot messages instead of calling Telegram. */
class RecordingBot extends TelegramBot {

    record Sent(long chatId, String text, String markup) { }

    final List<Sent> sent = new CopyOnWriteArrayList<>();

    RecordingBot() {
        super(HttpClient.newHttpClient(), "x");
    }

    @Override public void sendMessage(long chatId, String text) { sendMessage(chatId, text, null); }
    @Override public void sendMessage(long chatId, String text, String markup) { sent.add(new Sent(chatId, text, markup)); }
    @Override public void answerCallbackQuery(String id, String text) { }
    @Override public void editMessageText(long chatId, long messageId, String text) { }
}
```

`StandaloneContactHandlerTest.java`:

```java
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
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest=StandaloneContactHandlerTest`
Expected: compilation FAILURE — missing `StandaloneContactHandler`.

- [ ] **Step 3: Implement**

`MiniAppEvents.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import io.github.dev_abdulhay.telegramauth.service.AuthEventBus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Same after-commit rule as {@code AbstractSessionService#publishAfterCommit}, for non-session keys. */
final class MiniAppEvents {

    private MiniAppEvents() {
    }

    static void publishAfterCommit(AuthEventBus bus, String key, AuthEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    bus.publish(key, event);
                }
            });
        } else {
            bus.publish(key, event);
        }
    }
}
```

`StandaloneContactHandler.java`:

```java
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
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='StandaloneContactHandlerTest,StandaloneContactRoutingTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppEvents.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/StandaloneContactHandler.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/RecordingBot.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/StandaloneContactHandlerTest.java
git commit -m "feat(miniapp): save a phone shared in the bot chat outside any login"
```

---

### Task 8: AbstractMiniAppAuthController — constructor, auth, `/miniapp/session`, `/miniapp/me`

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppHttpException.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppSessionRequest.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppSessionResponse.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppMeResponse.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppHarness.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppSessionEndpointTest.java`

**Interfaces:**
- Consumes: Tasks 1, 4, 5, 6, 7 (`AuthChannel`, `AuthContext` 4-arg, validator, properties, `ClientIps.of`, `MiniAppBotResolver`, `MiniAppBot`, `StandaloneContactHandler`).
- Produces (later tasks add endpoints to this same class and reuse these private helpers):
  - `public abstract class AbstractMiniAppAuthController<U extends BaseTelegramUser, S extends BaseAuthSession>`; `public static final String BOT_ID_HEADER = "X-Telegram-Bot-Id"`
  - constructors `(AbstractSessionService<U,S> sessionService, AbstractTelegramUserService<U> userService, TelegramBotModule module, TelegramMiniAppProperties properties)` and the same `+ TenantBotRegistry<U,S> tenants` (nullable); throws `IllegalStateException` when `properties` is null or not enabled
  - protected fields `userService`, `properties`, `validator`, `bots` (`MiniAppBotResolver<U,S>`)
  - `protected StandaloneContactHandler<U> contactHandlerFor(TelegramBotModule module)`
  - private helpers used by Tasks 9/10: `Authed<U,S> authenticate(HttpServletRequest, Duration)`, record `Authed<A,B>(MiniAppBot<A,B> bot, MiniAppInitData data)` with `long telegramId()`; `U registerFrom(TelegramUserInfo)`; `static boolean isBlocked(BaseTelegramUser)`; `static boolean isBlank(String)`; `static MiniAppHttpException blocked()`; `static MiniAppHttpException approveFailed()`; `String clientIp(HttpServletRequest)`
  - `POST /miniapp/session` → `MiniAppSessionResponse`; `GET /miniapp/me` → `MiniAppMeResponse`
  - `MiniAppHttpException(HttpStatus status, Map<String,Object> body)`, `getStatus()`, `getBody()`
  - DTOs: `MiniAppSessionRequest(String initData, Long botId)`; `@JsonInclude(NON_NULL) MiniAppSessionResponse(String status, Map<String,Object> payload, boolean hasPhone, String startParam)`; `@JsonInclude(NON_NULL) MiniAppMeResponse(long telegramId, boolean hasPhone, String phone)`
  - Test harness `MiniAppHarness` (used by Tasks 9 and 10): see code below.

- [ ] **Step 1: Write the harness and failing tests**

`MiniAppHarness.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.example.demo.DemoSessionService;
import com.example.demo.DemoUser;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthApproveResult;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthContext;
import io.github.dev_abdulhay.telegramauth.api.dto.TelegramUserInfo;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One primary bot ({@code 123:ABC}), a DefaultAuthFlow with the given options,
 * stub repositories, and the Mini App controller under {@code /api/shop}.
 */
final class MiniAppHarness {

    static final ObjectMapper JSON = new ObjectMapper();

    @RestController
    @RequestMapping("/api/shop")
    static class TestMiniAppController extends AbstractMiniAppAuthController<DemoUser, DemoSession> {
        TestMiniAppController(DemoSessionService s, DemoUserService u, TelegramBotModule m,
                              TelegramMiniAppProperties p) {
            super(s, u, m, p);
        }
    }

    final List<AuthContext> contexts = new CopyOnWriteArrayList<>();
    final List<TelegramUserInfo> approved = new CopyOnWriteArrayList<>();
    volatile boolean handlerThrows;
    final RecordingBot bot = new RecordingBot();
    final TelegramBotModule module;
    final StubUserRepo userRepo = new StubUserRepo();
    final DemoUserService users = new DemoUserService(userRepo);
    final DemoSessionService sessions;
    final TelegramMiniAppProperties props = new TelegramMiniAppProperties();
    final TestMiniAppController controller;
    final MockMvc mvc;

    MiniAppHarness(DefaultAuthFlow.Options options) {
        module = TelegramBotModule.builder(TestInitData.TOKEN, "demo_bot")
                .bot(bot)
                .approveHandler((info, ctx) -> {
                    if (handlerThrows) throw new IllegalStateException("boom");
                    approved.add(info);
                    contexts.add(ctx);
                    return new AuthApproveResult(Map.of("tgId", info.telegramId()));
                })
                .build();
        sessions = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), module);
        new DefaultAuthFlow<>(users, sessions, module, options);
        props.setEnabled(true);
        controller = new TestMiniAppController(sessions, users, module, props);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    static String initData(long userId) {
        return TestInitData.initData(userId, Instant.now().getEpochSecond(), null);
    }

    static String tma(long userId) {
        return "tma " + initData(userId);
    }

    static String tma(long userId, long authDate) {
        return "tma " + TestInitData.initData(userId, authDate, null);
    }

    DemoUser user(long telegramId, String phone, BaseTelegramUser.Status status) {
        DemoUser u = new DemoUser();
        u.setTelegramId(telegramId);
        u.setFirstName("Ali");
        u.setPhone(phone);
        u.setStatus(status);
        return userRepo.save(u);
    }

    static JsonNode body(MvcResult r) throws Exception {
        String s = r.getResponse().getContentAsString();
        return s.isEmpty() ? JSON.nullNode() : JSON.readTree(s);
    }
}
```

`MiniAppSessionEndpointTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSessionService;
import com.example.demo.DemoUserService;
import com.example.demo.StubSessionRepo;
import com.example.demo.StubUserRepo;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppSessionEndpointTest {

    private static DefaultAuthFlow.Options opts(boolean requireContact) {
        return DefaultAuthFlow.Options.builder().requireContact(requireContact)
                .codeConfirmation(CodeConfirmation.BUTTON).build();
    }

    private static MvcResult session(MiniAppHarness h, String initData, Long botId) throws Exception {
        Map<String, Object> req = botId == null ? Map.of("initData", initData) : Map.of("initData", initData, "botId", botId);
        return h.mvc.perform(post("/api/shop/miniapp/session")
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req))).andReturn();
    }

    @Test
    void aNewUserSignsInThroughTheSameApproveHandlerWithTheMiniAppChannel() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        MvcResult r = session(h, TestInitData.initData(42L, Instant.now().getEpochSecond(), "tok_1"), null);

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        JsonNode b = body(r);
        assertThat(b.get("status").asText()).isEqualTo("APPROVED");
        assertThat(b.get("payload").get("tgId").asLong()).isEqualTo(42L);
        assertThat(b.get("hasPhone").asBoolean()).isFalse();
        assertThat(b.get("startParam").asText()).isEqualTo("tok_1");
        assertThat(h.users.findByTelegramId(42L)).isPresent();
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP);
            assertThat(ctx.getHostRef()).isNull();
        });
    }

    @Test
    void everyCallSignsInAgain() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        session(h, MiniAppHarness.initData(42L), null);
        session(h, MiniAppHarness.initData(42L), null);
        assertThat(h.approved).hasSize(2);
    }

    @Test
    void blockedUserIsForbidden() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.user(42L, null, BaseTelegramUser.Status.BLOCKED);
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(r).get("error").asText()).isEqualTo("blocked");
        assertThat(h.approved).isEmpty();
    }

    @Test
    void requireContactWithoutAPhoneAsksForItAndDoesNotCallTheHandler() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(true));
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("PHONE_REQUIRED");
        assertThat(body(r).get("hasPhone").asBoolean()).isFalse();
        assertThat(h.approved).isEmpty();

        // the first call registered user 42; give that row a phone (a second h.user(42L, …) would duplicate it)
        h.users.findByTelegramId(42L).orElseThrow().setPhone("998901234567");
        MvcResult again = session(h, MiniAppHarness.initData(42L), null);
        assertThat(body(again).get("status").asText()).isEqualTo("APPROVED");
        assertThat(body(again).get("hasPhone").asBoolean()).isTrue();
        assertThat(h.approved).singleElement().satisfies(i -> assertThat(i.phone()).isEqualTo("998901234567"));
    }

    @Test
    void aThrowingHandlerIs502WithoutDetails() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.handlerThrows = true;
        MvcResult r = session(h, MiniAppHarness.initData(42L), null);
        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("boom");
    }

    @Test
    void badExpiredOrForeignBotInitDataIs401() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        String good = MiniAppHarness.initData(42L);
        assertThat(session(h, good.replace("Q1", "Q2"), null).getResponse().getStatus()).isEqualTo(401);
        long twoHoursAgo = Instant.now().getEpochSecond() - 7200;
        assertThat(session(h, TestInitData.initData(42L, twoHoursAgo, null), null).getResponse().getStatus())
                .isEqualTo(401);
        assertThat(session(h, good, 777L).getResponse().getStatus()).isEqualTo(401);
        assertThat(session(h, "", null).getResponse().getStatus()).isEqualTo(401);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void meUsesTheRequestTtlAndReportsThePhone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        h.user(42L, "998901234567", BaseTelegramUser.Status.ACTIVE);
        long twoHoursAgo = Instant.now().getEpochSecond() - 7200; // beyond login-ttl, inside request-ttl
        MvcResult r = h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(42L, twoHoursAgo)))
                .andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("telegramId").asLong()).isEqualTo(42L);
        assertThat(body(r).get("hasPhone").asBoolean()).isTrue();
        assertThat(body(r).get("phone").asText()).isEqualTo("998901234567");

        MvcResult unknown = h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(43L))).andReturn();
        assertThat(body(unknown).get("hasPhone").asBoolean()).isFalse();
        assertThat(body(unknown).has("phone")).isFalse();
    }

    @Test
    void headerSchemeIsCaseInsensitiveButMissingOrMalformedHeadersAre401() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        String data = MiniAppHarness.initData(42L);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", "TMA  " + data))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", "Bearer " + data))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(h.mvc.perform(get("/api/shop/miniapp/me").header("Authorization", tma(42L))
                        .header(AbstractMiniAppAuthController.BOT_ID_HEADER, "not-a-number"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void theConstructorRefusesWhenTheLayerIsDisabled() {
        TelegramBotModule m = TelegramBotModule.builder(TestInitData.TOKEN, "demo_bot").bot(new RecordingBot()).build();
        DemoSessionService s = new DemoSessionService(new StubSessionRepo(), new TokenGenerator(), m);
        DemoUserService u = new DemoUserService(new StubUserRepo());
        assertThatThrownBy(() -> new MiniAppHarness.TestMiniAppController(s, u, m, new TelegramMiniAppProperties()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("telegram.mini-app.enabled=true");
        assertThatThrownBy(() -> new MiniAppHarness.TestMiniAppController(s, u, m, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theConstructorInstallsTheStandaloneContactHandlerOnThePrimaryModule() {
        MiniAppHarness h = new MiniAppHarness(opts(false));
        assertThat(h.module.getStandaloneContactHandler()).isInstanceOf(StandaloneContactHandler.class);
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest=MiniAppSessionEndpointTest`
Expected: compilation FAILURE — missing `AbstractMiniAppAuthController`.

- [ ] **Step 3: Implement**

`MiniAppHttpException.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import org.springframework.http.HttpStatus;

import java.util.Map;

/** A Mini App answer other than 200/401: status plus a small JSON body with no internals. */
public final class MiniAppHttpException extends RuntimeException {

    private final HttpStatus status;
    private final Map<String, Object> body;

    public MiniAppHttpException(HttpStatus status, Map<String, Object> body) {
        super(status.toString(), null, false, false);
        this.status = status;
        this.body = body;
    }

    public HttpStatus getStatus() { return status; }
    public Map<String, Object> getBody() { return body; }
}
```

`dto/MiniAppSessionRequest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

/** @param botId white-label tenant bot id; omit for the controller's own bot */
public record MiniAppSessionRequest(String initData, Long botId) {
}
```

`dto/MiniAppSessionResponse.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * @param status     {@code APPROVED} or {@code PHONE_REQUIRED}
 * @param payload    the approve handler's payload; absent on {@code PHONE_REQUIRED}
 * @param startParam the {@code startapp} value, as is; absent when none
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppSessionResponse(String status, Map<String, Object> payload, boolean hasPhone, String startParam) {
}
```

`dto/MiniAppMeResponse.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppMeResponse(long telegramId, boolean hasPhone, String phone) {
}
```

`AbstractMiniAppAuthController.java` (this task's version; Tasks 9 and 10 add endpoints to it):

```java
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
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppSessionRequest;
import io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppSessionResponse;
import io.github.dev_abdulhay.telegramauth.service.AbstractSessionService;
import io.github.dev_abdulhay.telegramauth.service.AbstractTelegramUserService;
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

import java.time.Duration;
import java.util.Map;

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

        U user = registerFrom(data.user());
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
        String phone = userService.findByTelegramId(a.telegramId()).map(BaseTelegramUser::getPhone).orElse(null);
        return new MiniAppMeResponse(a.telegramId(), !isBlank(phone), isBlank(phone) ? null : phone);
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

    /** Upsert from initData; a stored phone is kept. A BLOCKED user comes back unchanged. */
    private U registerFrom(TelegramUserInfo u) {
        return userService.register(u.telegramId(), null, u.firstName(), u.lastName(), u.username(),
                u.languageCode() == null ? "uz" : u.languageCode());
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
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest=MiniAppSessionEndpointTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppHttpException.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppSessionRequest.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppSessionResponse.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppMeResponse.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppHarness.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppSessionEndpointTest.java
git commit -m "feat(miniapp): add the Mini App controller with sign-in and /me"
```

---

### Task 9: `/miniapp/phone` and `/miniapp/phone/wait`

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppPhoneRequest.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppPhoneResponse.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppPhoneEndpointTest.java`

**Interfaces:**
- Consumes: Task 8 helpers (`authenticate`, `Authed`, `isBlocked`, `blocked()`); `validator.validateContact` (Task 4); `MiniAppEvents.publishAfterCommit` (Task 7); `MiniAppBot#phoneKey(long)` (Task 6); `AuthEvent.phoneLinked` (Task 1).
- Produces:
  - `POST /miniapp/phone` body `MiniAppPhoneRequest(String contact)` → `200 MiniAppPhoneResponse(true, phone)`; `401` bad or expired signature; `403 {error:"contact_not_own"}`; `403 {error:"blocked"}`
  - `GET /miniapp/phone/wait?timeout=15` → `DeferredResult<ResponseEntity<MiniAppPhoneResponse>>`: `200 {hasPhone:true, phone}` (immediately or on `PHONE_LINKED`), `200 {hasPhone:false}` on timeout, `429` above `phone-wait-max-concurrent`
  - `@JsonInclude(NON_NULL) MiniAppPhoneResponse(boolean hasPhone, String phone)`

- [ ] **Step 1: Write the failing tests**

`MiniAppPhoneEndpointTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppPhoneEndpointTest {

    private static final long USER = 42L;

    private static MiniAppHarness harness() {
        MiniAppHarness h = new MiniAppHarness(DefaultAuthFlow.Options.builder()
                .codeConfirmation(CodeConfirmation.OFF).build());
        h.user(USER, null, BaseTelegramUser.Status.ACTIVE);
        return h;
    }

    private static MvcResult postPhone(MiniAppHarness h, String contact) throws Exception {
        return h.mvc.perform(post("/api/shop/miniapp/phone")
                .header("Authorization", tma(USER))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("contact", contact)))).andReturn();
    }

    private static MvcResult startWait(MiniAppHarness h, String timeout) throws Exception {
        return h.mvc.perform(get("/api/shop/miniapp/phone/wait").param("timeout", timeout)
                .header("Authorization", tma(USER))).andReturn();
    }

    /** MockMvc has no container timer; fire the servlet async timeout by hand. */
    private static void fireTimeout(MvcResult r) throws Exception {
        MockAsyncContext ctx = (MockAsyncContext) r.getRequest().getAsyncContext();
        for (AsyncListener l : ctx.getListeners()) {
            l.onTimeout(new AsyncEvent(ctx));
        }
    }

    private static JsonNode dispatched(MiniAppHarness h, MvcResult async) throws Exception {
        return body(h.mvc.perform(asyncDispatch(async)).andReturn());
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    @Test
    void aSignedContactStoresThePhone() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(USER, "+998901234567", now()));
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("hasPhone").asBoolean()).isTrue();
        assertThat(body(r).get("phone").asText()).isEqualTo("998901234567");
        assertThat(h.users.findByTelegramId(USER).orElseThrow().getPhone()).isEqualTo("998901234567");
    }

    @Test
    void someoneElsesContactIs403() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(99L, "+998901234567", now()));
        assertThat(r.getResponse().getStatus()).isEqualTo(403);
        assertThat(h.users.findByTelegramId(USER).orElseThrow().getPhone()).isNull();
    }

    @Test
    void aContactSignedWithAnotherTokenIs401() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = postPhone(h, TestInitData.contact(USER, "+998901234567", now(), "999:OTHER"));
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void waitReturnsAtOnceWhenThePhoneIsAlreadyKnown() throws Exception {
        MiniAppHarness h = harness();
        // update the harness's user in place: the stub repo would happily hold a second row for USER
        h.users.findByTelegramId(USER).orElseThrow().setPhone("998901234567");
        MvcResult r = startWait(h, "5");
        JsonNode b = dispatched(h, r);
        assertThat(b.get("hasPhone").asBoolean()).isTrue();
        assertThat(b.get("phone").asText()).isEqualTo("998901234567");
    }

    @Test
    void aContactSentToTheBotWhileWaitingReleasesTheWait() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "5");
        assertThat(r.getRequest().isAsyncStarted()).isTrue();

        JsonNode update = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(Map.of("message", Map.of(
                "chat", Map.of("id", USER, "type", "private"),
                "from", Map.of("id", USER, "first_name", "Ali", "language_code", "uz"),
                "contact", Map.of("user_id", USER, "phone_number", "+998901234567")))));
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        try {
            ex.schedule(() -> h.module.getStandaloneContactHandler().accept(update), 300, TimeUnit.MILLISECONDS);
            JsonNode b = dispatched(h, r);
            assertThat(b.get("hasPhone").asBoolean()).isTrue();
            assertThat(b.get("phone").asText()).isEqualTo("998901234567");
        } finally {
            ex.shutdownNow();
            assertThat(ex.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void aPhonePostedFromTheMiniAppAlsoReleasesAPendingWait() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "5");
        postPhone(h, TestInitData.contact(USER, "+998901234567", now()));
        assertThat(dispatched(h, r).get("hasPhone").asBoolean()).isTrue();
    }

    @Test
    void timeoutAnswersHasPhoneFalse() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "1");
        fireTimeout(r);
        JsonNode b = dispatched(h, r);
        assertThat(b.get("hasPhone").asBoolean()).isFalse();
        assertThat(b.has("phone")).isFalse();
    }

    @Test
    void theFourthConcurrentWaitIs429AndAFinishedWaitFreesItsSlot() throws Exception {
        MiniAppHarness h = harness();
        MvcResult first = startWait(h, "5");
        startWait(h, "5");
        startWait(h, "5");
        MvcResult fourth = startWait(h, "5");
        assertThat(fourth.getResponse().getStatus()).isEqualTo(429);

        fireTimeout(first);
        MvcResult again = startWait(h, "5");
        assertThat(again.getRequest().isAsyncStarted()).isTrue();
    }

    @Test
    void timeoutIsClampedToTheConfiguredMaximum() throws Exception {
        MiniAppHarness h = harness();
        MvcResult r = startWait(h, "999");
        assertThat(r.getRequest().getAsyncContext().getTimeout())
                .isEqualTo(h.props.getPhoneWaitMaxTimeout().toMillis());
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest=MiniAppPhoneEndpointTest`
Expected: compilation FAILURE — missing `MiniAppPhoneRequest` / `MiniAppPhoneResponse`; once the DTOs exist, tests FAIL with 404 (no handler).

- [ ] **Step 3: Implement**

`dto/MiniAppPhoneRequest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

/** @param contact the {@code response} query string from {@code Telegram.WebApp.requestContact} */
public record MiniAppPhoneRequest(String contact) {
}
```

`dto/MiniAppPhoneResponse.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppPhoneResponse(boolean hasPhone, String phone) {
}
```

In `AbstractMiniAppAuthController.java` add these imports: `io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppPhoneRequest`, `io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppPhoneResponse`, `io.github.dev_abdulhay.telegramauth.service.AuthEvent`, `io.github.dev_abdulhay.telegramauth.service.AuthEventBus`, `org.springframework.web.bind.annotation.RequestParam`, `org.springframework.web.context.request.async.DeferredResult`, `java.util.concurrent.ConcurrentHashMap`, `java.util.concurrent.atomic.AtomicBoolean`, `java.util.function.Consumer`. Add a field after `bots`:

```java
    /** Open {@code /miniapp/phone/wait} requests per {@code phone:<bot>:<user>} key. */
    private final ConcurrentHashMap<String, Integer> waiters = new ConcurrentHashMap<>();
```

and these endpoints after `me`:

```java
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
        TelegramUserInfo u = a.data().user();
        userService.register(u.telegramId(), contact.phone(), u.firstName(), u.lastName(), u.username(),
                u.languageCode() == null ? "uz" : u.languageCode());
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
        String known = storedPhone(telegramId);
        if (known != null) {
            return immediate(ResponseEntity.ok(new MiniAppPhoneResponse(true, known)));
        }
        String key = a.bot().phoneKey(telegramId);
        if (!acquireWaitSlot(key)) {
            return immediate(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build());
        }

        long maxSeconds = Math.max(1, properties.getPhoneWaitMaxTimeout().toSeconds());
        long seconds = Math.max(1, Math.min(timeout, maxSeconds));
        DeferredResult<ResponseEntity<MiniAppPhoneResponse>> result = new DeferredResult<>(seconds * 1000);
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
        String late = storedPhone(telegramId);
        if (late != null && result.setResult(ResponseEntity.ok(new MiniAppPhoneResponse(true, late)))) {
            cleanup.run();
        }
        return result;
    }
```

Also add the import `java.util.concurrent.atomic.AtomicReference`.

Add the private helpers (next to the other helpers):

```java
    private String storedPhone(long telegramId) {
        String phone = userService.findByTelegramId(telegramId).map(BaseTelegramUser::getPhone).orElse(null);
        return isBlank(phone) ? null : phone;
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
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='MiniAppPhoneEndpointTest,MiniAppSessionEndpointTest'`
Expected: PASS. If `timeoutAnswersHasPhoneFalse` hangs, it means `MockAsyncContext` did not register the `StandardServletAsyncWebRequest` listener. Confirm with a breakpoint that `ctx.getListeners()` is non-empty; do not change production code to work around it.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppPhoneRequest.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppPhoneResponse.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppPhoneEndpointTest.java
git commit -m "feat(miniapp): accept a phone from the Mini App and long-poll for one shared in the bot"
```

---

### Task 10: `/miniapp/claim` and `/miniapp/claim/confirm`

**Files:**
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/ClaimRegistry.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppClaimRequest.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppConfirmRequest.java`
- Create: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppClaimResponse.java`
- Modify: `src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java`
- Test: `src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppClaimEndpointTest.java`

**Interfaces:**
- Consumes: Task 8 helpers (`authenticate`, `registerFrom`, `isBlocked`, `isBlank`, `blocked()`, `approveFailed()`); `AbstractSessionService#findByRawToken`, `hash`, `awaitCode`, `reject`, `approve(String, U, AuthChannel)` (Task 1); `ConfirmCodeChallenge` (Task 2); `CodeStrikeTracker(Duration, Duration, int)`, `remaining(long)`, `strike(long)`, `clear(long)`; `DefaultAuthFlow.Options#codeConfirmation()`, `codeButtons()`, `effectiveMaxCodeAttempts()`, `requireContact()`, `codeCooldown()`, `codeCooldownMax()`, `codeCooldownThreshold()`.
- Produces:
  - `POST /miniapp/claim {token}` → `200 {status:"APPROVED"}` | `200 {status:"AWAITING_CODE", choices, ip, userAgent}` | `409 {status:"PHONE_REQUIRED"}` | `410` | `403 {error:"blocked"}` | `429 {status:"COOLDOWN", retryAfterSeconds}` | `502 {error:"approve_failed"}`
  - `POST /miniapp/claim/confirm {token, code}` → `200 APPROVED` | `422 {status:"WRONG_CODE", attemptsLeft}` | `403 {status:"REJECTED"}` | `400 {error:"code_required"}` | `410` | `429` | `502`
  - `@JsonInclude(NON_NULL) MiniAppClaimResponse(String status, List<Integer> choices, String ip, String userAgent, Integer attemptsLeft)` with `approved()`, `awaitingCode(List<Integer>, String, String)`, `wrongCode(int)`, `rejected()`
  - `ClaimRegistry` (package-private): `open(String tokenHash, long telegramId, Instant expiresAt)`, `Claim get(String tokenHash)` (null if absent/expired), `int recordWrongGuess(String tokenHash)` (attempts used after this one; 0 if absent), `void close(String tokenHash)`; `record Claim(long telegramId, int used, Instant expiresAt)`

- [ ] **Step 1: Write the failing tests**

`MiniAppClaimEndpointTest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import com.example.demo.DemoSession;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.dev_abdulhay.telegramauth.api.dto.AuthChannel;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession;
import io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession.Status;
import io.github.dev_abdulhay.telegramauth.entity.BaseTelegramUser;
import io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.security.ConfirmCode;
import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.JSON;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.body;
import static io.github.dev_abdulhay.telegramauth.miniapp.MiniAppHarness.tma;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MiniAppClaimEndpointTest {

    private static final long USER = 42L;

    private static DefaultAuthFlow.Options.Builder opts(CodeConfirmation mode) {
        return DefaultAuthFlow.Options.builder().codeConfirmation(mode);
    }

    private static MvcResult claim(MiniAppHarness h, long userId, String token) throws Exception {
        return h.mvc.perform(post("/api/shop/miniapp/claim")
                .header("Authorization", tma(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("token", token)))).andReturn();
    }

    private static MvcResult confirm(MiniAppHarness h, long userId, String token, Integer code) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("token", token);
        req.put("code", code);
        return h.mvc.perform(post("/api/shop/miniapp/claim/confirm")
                .header("Authorization", tma(userId))
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req))).andReturn();
    }

    private static Status statusOf(Object entity) {
        return ((BaseAuthSession) entity).getStatus();
    }

    private static int codeOf(MiniAppHarness h, String raw) {
        return ConfirmCode.of(h.sessions.hash(raw));
    }

    @Test
    void withoutACodeStepTheClaimApprovesTheBrowserSessionWithItsHostRef() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        var created = h.sessions.create("1.2.3.4", "BrowserUA", "cart:7");
        List<AuthEvent> events = new ArrayList<>();
        h.module.getBus().subscribe(h.sessions.hash(created.rawToken()), events::add);

        MvcResult r = claim(h, USER, created.rawToken());

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("APPROVED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
        assertThat(events).singleElement().satisfies(ev -> {
            assertThat(ev.type()).isEqualTo(AuthEvent.Type.APPROVED);
            assertThat(ev.payload()).containsEntry("tgId", USER); // what the browser poll receives
        });
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP_CLAIM);
            assertThat(ctx.getHostRef()).isEqualTo("cart:7");
            assertThat(ctx.getIpAddress()).isEqualTo("1.2.3.4");
        });

        assertThat(claim(h, USER, created.rawToken()).getResponse().getStatus()).isEqualTo(410);
    }

    @Test
    void buttonModeMovesTheSessionToAwaitingCodeAndOffersChoices() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).codeButtons(4).build());
        var created = h.sessions.create("1.2.3.4", "BrowserUA");
        List<AuthEvent> events = new ArrayList<>();
        h.module.getBus().subscribe(h.sessions.hash(created.rawToken()), events::add);

        MvcResult r = claim(h, USER, created.rawToken());

        JsonNode b = body(r);
        assertThat(b.get("status").asText()).isEqualTo("AWAITING_CODE");
        List<Integer> choices = new ArrayList<>();
        b.get("choices").forEach(n -> choices.add(n.asInt()));
        assertThat(choices).hasSize(4).contains(codeOf(h, created.rawToken()));
        assertThat(b.get("ip").asText()).isEqualTo("1.2.3.4");
        assertThat(b.get("userAgent").asText()).isEqualTo("BrowserUA");
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);
        assertThat(events).extracting(AuthEvent::type).containsExactly(AuthEvent.Type.AWAITING_CODE); // poll → 202
        assertThat(h.approved).isEmpty();
    }

    @Test
    void typedModeOffersNoChoices() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.TYPED).build());
        var created = h.sessions.create("ip", "ua");
        JsonNode b = body(claim(h, USER, created.rawToken()));
        assertThat(b.get("status").asText()).isEqualTo("AWAITING_CODE");
        assertThat(b.get("choices")).isEmpty();
    }

    @Test
    void theRightCodeApproves() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua", "cart:9");
        claim(h, USER, created.rawToken());

        MvcResult r = confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken()));

        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(r).get("status").asText()).isEqualTo("APPROVED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.APPROVED);
        assertThat(h.contexts).singleElement().satisfies(ctx -> {
            assertThat(ctx.getChannel()).isEqualTo(AuthChannel.MINI_APP_CLAIM);
            assertThat(ctx.getHostRef()).isEqualTo("cart:9");
        });
        assertThat(confirm(h, USER, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
    }

    @Test
    void wrongCodesBurnAttemptsThenRejectAndCoolTheUserDown() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).maxCodeAttempts(2).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        int wrong = (codeOf(h, created.rawToken()) + 1) % 100;

        MvcResult first = confirm(h, USER, created.rawToken(), wrong);
        assertThat(first.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(first).get("attemptsLeft").asInt()).isEqualTo(1);

        MvcResult second = confirm(h, USER, created.rawToken(), wrong);
        assertThat(second.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(second).get("status").asText()).isEqualTo("REJECTED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.REJECTED);

        assertThat(confirm(h, USER, created.rawToken(), wrong).getResponse().getStatus()).isEqualTo(410);

        var next = h.sessions.create("ip", "ua");
        MvcResult cooled = claim(h, USER, next.rawToken());
        assertThat(cooled.getResponse().getStatus()).isEqualTo(429);
        assertThat(body(cooled).get("status").asText()).isEqualTo("COOLDOWN");
        assertThat(statusOf(next.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void aConfirmFromAnotherAccountOrForAForgottenClaimIsGone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());

        assertThat(confirm(h, 77L, created.rawToken(), codeOf(h, created.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
        assertThat(statusOf(created.entity())).isEqualTo(Status.AWAITING_CODE);

        // a session moved to AWAITING_CODE by the bot, never claimed here
        var botSide = h.sessions.create("ip", "ua");
        h.sessions.awaitCode(h.sessions.hash(botSide.rawToken()));
        assertThat(confirm(h, USER, botSide.rawToken(), codeOf(h, botSide.rawToken())).getResponse().getStatus())
                .isEqualTo(410);
    }

    @Test
    void requireContactWithoutAPhoneIsAConflictAndLeavesTheSessionPending() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).requireContact(true).build());
        var created = h.sessions.create("ip", "ua");
        MvcResult r = claim(h, USER, created.rawToken());
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(body(r).get("status").asText()).isEqualTo("PHONE_REQUIRED");
        assertThat(statusOf(created.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void unknownExpiredOrForeignBotSessionsAreGone() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        assertThat(claim(h, USER, "no-such-token").getResponse().getStatus()).isEqualTo(410);

        var expired = h.sessions.create("ip", "ua");
        ((BaseAuthSession) expired.entity()).setExpiresAt(OffsetDateTime.now().minusMinutes(1));
        assertThat(claim(h, USER, expired.rawToken()).getResponse().getStatus()).isEqualTo(410);

        var foreign = h.sessions.create("ip", "ua");
        ((DemoSession) foreign.entity()).setBotUserId(555L);
        assertThat(claim(h, USER, foreign.rawToken()).getResponse().getStatus()).isEqualTo(410);
        assertThat(statusOf(foreign.entity())).isEqualTo(Status.PENDING);
        assertThat(h.approved).isEmpty();
    }

    @Test
    void blockedUsersAndThrowingHandlers() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.OFF).build());
        h.user(USER, null, BaseTelegramUser.Status.BLOCKED);
        var created = h.sessions.create("ip", "ua");
        assertThat(claim(h, USER, created.rawToken()).getResponse().getStatus()).isEqualTo(403);

        h.handlerThrows = true;
        var other = h.sessions.create("ip", "ua");
        MvcResult r = claim(h, 43L, other.rawToken());
        assertThat(r.getResponse().getStatus()).isEqualTo(502);
        assertThat(body(r).get("error").asText()).isEqualTo("approve_failed");
        assertThat(statusOf(other.entity())).isEqualTo(Status.PENDING);
    }

    @Test
    void aMissingCodeIsABadRequest() throws Exception {
        MiniAppHarness h = new MiniAppHarness(opts(CodeConfirmation.BUTTON).build());
        var created = h.sessions.create("ip", "ua");
        claim(h, USER, created.rawToken());
        assertThat(confirm(h, USER, created.rawToken(), null).getResponse().getStatus()).isEqualTo(400);
    }
}
```

`created.entity()` is typed `BaseAuthSession`; the `(DemoSession)` cast in `unknownExpiredOrForeignBotSessionsAreGone` is safe because `DemoSessionService` builds `DemoSession`. If `DemoSession` is not public, cast to `BaseAuthSession` instead (`setBotUserId` is declared there).

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -q test -Dtest=MiniAppClaimEndpointTest`
Expected: tests FAIL with 404 status assertions (no `/miniapp/claim` handler yet).

- [ ] **Step 3: Implement**

`ClaimRegistry.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp;

import java.time.Instant;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Open Mini App claims, keyed by token hash: who claimed the session and how many
 * wrong codes they have spent. JVM-local like {@code DefaultAuthFlow}'s pending
 * logins; an entry dies with its session ({@code expiresAt}), and losing one (a
 * restart) just makes the next confirm answer {@code 410}.
 */
final class ClaimRegistry {

    private static final int MAX_ENTRIES = 10_000;

    record Claim(long telegramId, int used, Instant expiresAt) { }

    private final ConcurrentHashMap<String, Claim> claims = new ConcurrentHashMap<>();

    void open(String tokenHash, long telegramId, Instant expiresAt) {
        purge();
        if (claims.size() >= MAX_ENTRIES && !claims.containsKey(tokenHash)) {
            claims.entrySet().stream()
                    .min(Comparator.comparing(e -> e.getValue().expiresAt()))
                    .ifPresent(oldest -> claims.remove(oldest.getKey(), oldest.getValue()));
        }
        claims.put(tokenHash, new Claim(telegramId, 0, expiresAt));
    }

    /** @return the live claim, or {@code null} when absent or past its session's expiry */
    Claim get(String tokenHash) {
        Claim c = claims.get(tokenHash);
        if (c == null) return null;
        if (c.expiresAt().isBefore(Instant.now())) {
            claims.remove(tokenHash, c);
            return null;
        }
        return c;
    }

    /** @return attempts used including this one; {@code 0} when no claim exists */
    int recordWrongGuess(String tokenHash) {
        Claim updated = claims.computeIfPresent(tokenHash,
                (k, c) -> new Claim(c.telegramId(), c.used() + 1, c.expiresAt()));
        return updated == null ? 0 : updated.used();
    }

    void close(String tokenHash) {
        claims.remove(tokenHash);
    }

    private void purge() {
        Instant now = Instant.now();
        claims.values().removeIf(c -> c.expiresAt().isBefore(now));
    }
}
```

`dto/MiniAppClaimRequest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

/** @param token the raw session token — the Mini App's {@code start_param} */
public record MiniAppClaimRequest(String token) {
}
```

`dto/MiniAppConfirmRequest.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

public record MiniAppConfirmRequest(String token, Integer code) {
}
```

`dto/MiniAppClaimResponse.java`:

```java
package io.github.dev_abdulhay.telegramauth.miniapp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * @param status       {@code APPROVED}, {@code AWAITING_CODE}, {@code WRONG_CODE} or {@code REJECTED}
 * @param choices      numbers to offer on {@code AWAITING_CODE} ({@code BUTTON}); empty for {@code TYPED}
 * @param ip           the browser session's IP, to show on the confirmation screen
 * @param userAgent    the browser session's user agent, likewise
 * @param attemptsLeft on {@code WRONG_CODE}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MiniAppClaimResponse(String status, List<Integer> choices, String ip, String userAgent,
                                   Integer attemptsLeft) {

    public static MiniAppClaimResponse approved() {
        return new MiniAppClaimResponse("APPROVED", null, null, null, null);
    }

    public static MiniAppClaimResponse awaitingCode(List<Integer> choices, String ip, String userAgent) {
        return new MiniAppClaimResponse("AWAITING_CODE", choices, ip, userAgent, null);
    }

    public static MiniAppClaimResponse wrongCode(int attemptsLeft) {
        return new MiniAppClaimResponse("WRONG_CODE", null, null, null, attemptsLeft);
    }

    public static MiniAppClaimResponse rejected() {
        return new MiniAppClaimResponse("REJECTED", null, null, null, null);
    }
}
```

In `AbstractMiniAppAuthController.java` add these imports: `io.github.dev_abdulhay.telegramauth.entity.BaseAuthSession.Status`, `io.github.dev_abdulhay.telegramauth.flow.CodeConfirmation`, `io.github.dev_abdulhay.telegramauth.flow.CodeStrikeTracker`, `io.github.dev_abdulhay.telegramauth.flow.ConfirmCodeChallenge`, `io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow`, `io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppClaimRequest`, `io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppClaimResponse`, `io.github.dev_abdulhay.telegramauth.miniapp.dto.MiniAppConfirmRequest`, `java.time.OffsetDateTime`, `java.util.List`. Add fields after `waiters`:

```java
    private final ClaimRegistry claims = new ClaimRegistry();
    /** One cooldown ladder per bot, separate from the bot chat's own ladder. */
    private final ConcurrentHashMap<Long, CodeStrikeTracker> strikes = new ConcurrentHashMap<>();
```

Endpoints (after `waitForPhone`):

```java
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

        U user = registerFrom(a.data().user());
        if (isBlocked(user)) {
            throw blocked();
        }
        DefaultAuthFlow.Options options = bot.flowOptions();
        if (options.requireContact() && isBlank(user.getPhone())) {
            throw new MiniAppHttpException(HttpStatus.CONFLICT, Map.of("status", "PHONE_REQUIRED"));
        }
        checkCooldown(bot, a.telegramId());

        String hash = bot.sessions().hash(token);
        if (options.codeConfirmation() == CodeConfirmation.OFF) {
            approveOrFail(bot, hash, user);
            return ResponseEntity.ok(MiniAppClaimResponse.approved());
        }
        if (!bot.sessions().awaitCode(hash)) {
            throw gone();
        }
        claims.open(hash, a.telegramId(), session.getExpiresAt().toInstant());
        List<Integer> choices = options.codeConfirmation() == CodeConfirmation.BUTTON
                ? new ConfirmCodeChallenge(bot.module().getConfirmCodeGenerator()).choices(hash, options.codeButtons())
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
            throw blocked();
        }
        checkCooldown(bot, a.telegramId());

        if (new ConfirmCodeChallenge(bot.module().getConfirmCodeGenerator()).check(hash, body.code())) {
            approveOrFail(bot, hash, user);
            claims.close(hash);
            strikesFor(bot).clear(a.telegramId());
            return ResponseEntity.ok(MiniAppClaimResponse.approved());
        }

        int max = bot.flowOptions().effectiveMaxCodeAttempts();
        int used = claims.recordWrongGuess(hash);
        log.warn("wrong Mini App confirmation code from telegramId={} ({} of {} attempts used) — possible phishing",
                a.telegramId(), used, max);
        if (max - used > 0) {
            return ResponseEntity.unprocessableEntity().body(MiniAppClaimResponse.wrongCode(max - used));
        }
        bot.sessions().reject(hash);
        claims.close(hash);
        strikesFor(bot).strike(a.telegramId());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(MiniAppClaimResponse.rejected());
    }
```

Private helpers:

```java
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
```

`s.getBotUserId() == bot.botUserId()` compares `Long` with `long`; it unboxes, so the comparison is correct.

- [ ] **Step 4: Run tests to verify they pass**

Run: `mvn -q test -Dtest='MiniAppClaimEndpointTest,MiniAppPhoneEndpointTest,MiniAppSessionEndpointTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/ClaimRegistry.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppClaimRequest.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppConfirmRequest.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/dto/MiniAppClaimResponse.java \
  src/main/java/io/github/dev_abdulhay/telegramauth/miniapp/AbstractMiniAppAuthController.java \
  src/test/java/io/github/dev_abdulhay/telegramauth/miniapp/MiniAppClaimEndpointTest.java
git commit -m "feat(miniapp): confirm a browser login from the Mini App with number matching"
```

---

### Task 11: README, CHANGELOG, version 0.6.0, full build

**Files:**
- Modify: `README.md` (install snippets lines ~66 and ~73, the "Upgrading from 0.4.x?" note ~85, REST API table ~258-263, Configuration reference ~461+, new "Upgrading to 0.6.0" section before "## Upgrading to 0.5.0" ~548, new "## Mini App" section before "## Status & roadmap" ~1766)
- Modify: `CHANGELOG.md` (new `## [0.6.0] - 2026-10-09` above `## [0.5.0]`)
- Modify: `pom.xml:10` (`<version>0.6.0</version>`)

**Interfaces:**
- Consumes: every public name from Tasks 1–10, exactly as defined there.
- Produces: documentation only.

- [ ] **Step 1: Bump the version**

`pom.xml` line 10: `<version>0.5.0</version>` → `<version>0.6.0</version>`. In `README.md`, change both install snippets (`<version>0.5.0</version>` and `...:0.5.0")`) to `0.6.0`. Change the "Upgrading from 0.4.x?" callout at ~line 85 to read: `> **Upgrading?** See [Upgrading to 0.6.0](#upgrading-to-060) (no forced changes) and [Upgrading to 0.5.0](#upgrading-to-050) (one new column).` Leave `examples/basic-auth/pom.xml` (pinned to 0.4.0) alone.

- [ ] **Step 2: REST API table and configuration reference**

In "## REST API (per module)", change the `POST /session` row to:

```markdown
| `POST` | `/session` | Create a login session → `{ token, botDeepLink, expiresAt, transports, miniAppLink? }`; `miniAppLink` appears only when `telegram.mini-app.enabled=true` and `app-name` is set; `429` when the IP exceeds `maxPendingPerIp`. |
```

In "## Configuration reference", after the global properties table, add:

```markdown
Mini App layer (`telegram.mini-app.*`, see [Mini App](#mini-app)):

| Property | Default | Purpose |
|----------|---------|---------|
| `telegram.mini-app.enabled` | `false` | Turns the layer on; `AbstractMiniAppAuthController` refuses to start without it. |
| `telegram.mini-app.app-name` | — | Mini App short name from BotFather; without it `miniAppLink` is `null`. |
| `telegram.mini-app.login-ttl` | `1h` | Max age of `initData` for `/miniapp/session` and `/miniapp/claim[/confirm]`. |
| `telegram.mini-app.request-ttl` | `24h` | Max age of `initData` for `/miniapp/me`, `/miniapp/phone`, `/miniapp/phone/wait`. |
| `telegram.mini-app.create-user-on-contact` | `false` | Create a user from a contact sent to the bot even without a previous sign-in. |
| `telegram.mini-app.phone-wait-max-timeout` | `30s` | Upper bound for `/miniapp/phone/wait?timeout=`. |
| `telegram.mini-app.phone-wait-max-concurrent` | `3` | Concurrent `/miniapp/phone/wait` per user; more get `429`. |
```

- [ ] **Step 3: "Upgrading to 0.6.0" section**

Insert before `## Upgrading to 0.5.0`:

````markdown
## Upgrading to 0.6.0

0.6.0 adds the [Mini App](#mini-app) layer. It is off unless you set
`telegram.mini-app.enabled=true`, and nothing is forced: no schema change, no
new required bean.

Source-level changes to check:

- **`AuthEvent.Type` has a new constant, `PHONE_LINKED`.** If you `switch` over
  `AuthEvent.Type` in an exhaustive switch *expression* without `default`, it
  no longer compiles — add a `PHONE_LINKED` branch. A plain `switch` statement
  keeps compiling.
- **`AuthContext#getChannel()`** tells the approve handler where an approval
  came from: `BOT`, `MINI_APP` or `MINI_APP_CLAIM`. Existing constructors report
  `BOT`.
- **`AbstractSessionService#approve(tokenHash, user, AuthChannel)`** is the new
  primary overload. `approve(tokenHash, user)` still exists and means `BOT`; if
  you overrode it, override the three-argument one too, or Mini App claims will
  bypass your override.
- **`CreateSessionResponse`** gained a nullable `miniAppLink` component. The
  four-argument constructor still exists; the JSON omits the field when it is
  `null`.
- **Contacts with no login in progress** still go to your `fallback` unless the
  Mini App layer is enabled, in which case they go to its
  `StandaloneContactHandler` first.
````

- [ ] **Step 4: "Mini App" section**

Insert before `## Status & roadmap`:

````markdown
## Mini App

A second way to sign in — from a Telegram Mini App — plus a way to collect the
user's phone number outside any login, so a shop can ask for it at checkout
without sending the user to the chat. Opt-in:

```yaml
telegram:
  mini-app:
    enabled: true
    app-name: store        # BotFather short name; enables miniAppLink on POST /session
```

The library still issues no tokens of its own: your one
`TelegramAuthApproveHandler` serves the bot and the Mini App alike and returns
the app session as its payload. `AuthContext#getChannel()` tells you which
entry point called it.

### The controller

Subclass it exactly like `AbstractTelegramAuthController`:

```java
@RestController
@RequestMapping("/api/shop")
public class ShopMiniAppController extends AbstractMiniAppAuthController<ShopUser, ShopSession> {
    public ShopMiniAppController(ShopSessionService sessions, ShopUserService users,
                                 TelegramBotModule module, TelegramMiniAppProperties properties) {
        super(sessions, users, module, properties);
    }
}
```

`TelegramMiniAppProperties` is always available as a bean; the constructor
throws `IllegalStateException` when `telegram.mini-app.enabled` is not `true`.
White-label hosts pass their `TenantBotRegistry<U, S>` as a fifth argument and
send the tenant's bot id in `botId` (session body) or the `X-Telegram-Bot-Id`
header; an unknown or stopped tenant is `401`.

| Method | Path | Auth | Result |
|---|---|---|---|
| `POST` | `/miniapp/session` | `{ initData, botId? }`, `login-ttl` | `200 { status: "APPROVED", payload, hasPhone, startParam? }` or `200 { status: "PHONE_REQUIRED", hasPhone: false, startParam? }`; `403 { error: "blocked" }`; `502 { error: "approve_failed" }` |
| `GET` | `/miniapp/me` | `Authorization: tma <initData>`, `request-ttl` | `{ telegramId, hasPhone, phone? }` |
| `POST` | `/miniapp/phone` | `tma`, `request-ttl` | body `{ contact }` → `{ hasPhone: true, phone }`; `401` bad signature; `403` someone else's contact |
| `GET` | `/miniapp/phone/wait?timeout=15` | `tma`, `request-ttl` | `{ hasPhone: true, phone }` or, on timeout, `{ hasPhone: false }`; `429` above `phone-wait-max-concurrent` |
| `POST` | `/miniapp/claim` | `tma`, `login-ttl` | body `{ token }` → `{ status: "APPROVED" }` or `{ status: "AWAITING_CODE", choices, ip, userAgent }`; `409 { status: "PHONE_REQUIRED" }`; `410`; `429 { status: "COOLDOWN", retryAfterSeconds }` |
| `POST` | `/miniapp/claim/confirm` | `tma`, `login-ttl` | body `{ token, code }` → `{ status: "APPROVED" }`; `422 { status: "WRONG_CODE", attemptsLeft }`; `403 { status: "REJECTED" }`; `410` |

Any invalid, expired or foreign-bot `initData` is `401` with an empty body.
`requireContact` and `codeConfirmation` come from the `DefaultAuthFlow` wired
to the same module (`TelegramBotModule#getFlowOptions()`); with no flow wired
the defaults apply (code step `BUTTON`, no contact requirement).
`requireApproval` does not apply: the user opened the Mini App in their own
Telegram.

### Sign-in and phone, inside the Mini App

```
Mini App ── POST /miniapp/session {initData} ──► APPROVED + payload   (done)
                                             └─► PHONE_REQUIRED
   ├─ requestContact() ─► POST /miniapp/phone {contact} ─► hasPhone: true
   └─ on any failure: user sends the contact in the bot chat,
      Mini App waits on GET /miniapp/phone/wait ─► hasPhone: true
then POST /miniapp/session again ─► APPROVED
```

`requestContact()` hands the page a signed `contact=…&auth_date=…&hash=…`
string in current `telegram-web-app.js`. Telegram does not document that
shape, so treat `/miniapp/phone` as the fast path only and always fall back to
`/miniapp/phone/wait`. A contact that reaches the bot with no login in
progress is saved by `StandaloneContactHandler` (private chats only, own
contact only, never a `BLOCKED` user, unknown users only with
`create-user-on-contact=true`), which replies with
`FlowMessages.Key.MINI_APP_CONTACT_SAVED`. The controller installs it on its
module (and on each tenant module it resolves); it does not claim the
`onContact` slot. If your code claimed `onContact` itself, it keeps every
contact — forward the ones you do not own to
`module.getStandaloneContactHandler()`.

### Browser login confirmed in the Mini App

```
browser  POST /session ─► { token, miniAppLink }   (show link / QR)
browser  GET /session/{token}/poll?since=PENDING   (as before)
Mini App opens with start_param = token
Mini App POST /miniapp/session                     (its own sign-in)
Mini App POST /miniapp/claim {token}
   ├─ codeConfirmation OFF ─► APPROVED; browser poll gets the payload
   └─ otherwise ─► AWAITING_CODE + choices; browser poll gets 202 + confirmCode
Mini App POST /miniapp/claim/confirm {token, code} ─► APPROVED
```

The approve handler receives the browser session's IP, user agent and
`hostRef` with `channel = MINI_APP_CLAIM`, so a guest cart can be merged by
`hostRef` exactly as for a bot login. Sessions are single-use: a repeated
claim or confirm is `410`. Wrong codes follow the flow's
`maxCodeAttempts`, then reject the session and start a cooldown
(`codeCooldown*`) — a ladder of its own, separate from the bot chat's.
Claims live in memory: a restart between claim and confirm answers `410`, and
the user claims again.

### Security notes

- `Authorization: tma <initData>` is a bearer credential for `request-ttl`
  (24h by default). The library never logs it, the `initData` or a signed
  contact — **keep it out of your own access logs and proxies too.**
- Waiting (`/miniapp/phone/wait`) is JVM-local, like `/session/{token}/poll`.
  With several replicas, the contact and the wait must reach the same one.
- Build Mini App links yourself with
  `MiniAppLinks.startAppLink(botUsername, appName, ref)` — `ref` must be
  `[A-Za-z0-9_-]`, 1..512 characters.
````

Before saving, re-read each snippet against the code from Tasks 1–10. Check the constructor parameter order, the endpoint paths, the response field names (`hasPhone`, `startParam`, `choices`, `attemptsLeft`, `retryAfterSeconds`), the header name `X-Telegram-Bot-Id` and the property names. Fix any mismatch in the README, not in the code.

- [ ] **Step 5: CHANGELOG**

Insert above `## [0.5.0] - 2026-09-15`:

```markdown
## [0.6.0] - 2026-10-09

A second way in: **Telegram Mini App sign-in**, plus phone capture outside any
login so an app can ask for a number at checkout without sending the user to
the chat. All of it is opt-in behind `telegram.mini-app.enabled=true`; the
`/start <token>` flow is unchanged and no schema change is required.

### Added
- `io.github.dev_abdulhay.telegramauth.miniapp`: `MiniAppInitDataValidator`
  (Telegram `WebAppData` HMAC, constant-time compare, `login-ttl` /
  `request-ttl`, 30s clock skew), `MiniAppInitData`, `MiniAppContact`,
  `MiniAppInitDataException` (`EMPTY`, `MALFORMED`, `BAD_HASH`, `EXPIRED`,
  `UNKNOWN_BOT` — always `401`), `AbstractMiniAppAuthController<U, S>` with
  `/miniapp/session`, `/miniapp/me`, `/miniapp/phone`, `/miniapp/phone/wait`,
  `/miniapp/claim` and `/miniapp/claim/confirm`, `StandaloneContactHandler`,
  `MiniAppBot`, `MiniAppBotResolver`, `MiniAppLinks`, `MiniAppHttpException`,
  `TelegramMiniAppProperties` (`telegram.mini-app.*`) and
  `TelegramMiniAppAutoConfiguration`; request/response records in
  `miniapp.dto`.
- `AuthChannel` (`BOT`, `MINI_APP`, `MINI_APP_CLAIM`) and
  `AuthContext#getChannel()`.
- `AbstractSessionService#approve(String, U, AuthChannel)`.
- `AuthEvent.Type.PHONE_LINKED` and `AuthEvent.phoneLinked(String)`.
- `CreateSessionResponse#miniAppLink` (nullable, omitted from JSON when null).
- `TelegramBotModule#setStandaloneContactHandler` /
  `getStandaloneContactHandler` (SPI) and `setFlowOptions` / `getFlowOptions`.
- `TenantBotRegistry#runningBot(long)`.
- `ConfirmCodeChallenge`, shared by the bot flow and the Mini App.
- `ClientIps.of(HttpServletRequest, TelegramBotModule)`.
- `FlowMessages.Key.MINI_APP_CONTACT_SAVED` (uz/ru/en).

### Changed
- `DefaultAuthFlow` now publishes its `Options` on its module and, for a
  contact with no login in progress, tries the module's standalone contact
  handler before the fallback. `BotUpdateDispatcher` does the same when no
  `onContact` handler is claimed. With the Mini App layer off nothing is
  registered there, so behaviour is unchanged.
- `approve(String, U)` now delegates to the new overload with `AuthChannel.BOT`.

### Compatibility
- **`AuthEvent.Type.PHONE_LINKED` breaks exhaustive `switch` *expressions*
  over `AuthEvent.Type` that have no `default`** — add a branch. `switch`
  statements are unaffected.
- A host that overrode `approve(String, U)` must also override the
  three-argument overload to cover Mini App claims.
```

- [ ] **Step 6: Full clean build**

Run: `mvn -q clean test`
Expected: BUILD SUCCESS, every test green. On failure, fix the code (not the tests written in earlier tasks) and re-run.

- [ ] **Step 7: Commit**

```bash
git add README.md CHANGELOG.md pom.xml
git commit -m "docs(miniapp): document the Mini App layer and release 0.6.0"
```

---

## Self-review (done while writing)

- **Spec coverage:** §3 → Task 4; §4 (D4, D8) → Task 6, and Task 8 for header/body `botId`; §5.1 → Task 8; §6.1 → Task 9; §6.2 handler and routing → Tasks 3 and 7, `wait` → Task 9; `AuthEvent` → Task 1; §7 (D2, D3, D10) → Tasks 5 and 10; `ConfirmCodeChallenge` → Task 2; §8 D7 → TTL choice per endpoint, Tasks 8–10; D9 → Task 9; D11 → validator and controller never log data (Task 4 test pins the exception message); D12 → Tasks 8 and 10; §9 → Tasks 1, 2, 3, 5, 6; §10 → Task 5; §13 tests → spread across Tasks 4, 7, 8, 9, 10; §14 → Task 11.
- **Type consistency:** `MiniAppBot.phoneKey(long,long)` / `phoneKey(long)`, `MiniAppBot.idOf`, `flowOptions()`; `MiniAppBotResolver.resolve(Long)` / `primary()`; `StandaloneContactHandler(module, users, boolean).install()`; `approve(String, U, AuthChannel)`; `TenantBotRegistry.runningBot(long)`; `ClientIps.of(req, module)`; DTO field names match the tests and the README.
- **Stub-repo caveat for test authors:** `StubUserRepo` does not enforce a unique `telegram_id`, and `findByTelegramId` returns the first match. Tests therefore change an existing user in place instead of calling `MiniAppHarness#user` a second time for the same id.
