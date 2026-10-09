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
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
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
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Checks the signature and age of a Telegram-signed query string.
     *
     * @return every field except {@code hash}, URL-decoded, unmodifiable
     * @throws MiniAppInitDataException with {@code EMPTY}, {@code MALFORMED},
     *         {@code BAD_HASH} or {@code EXPIRED}
     */
    public Map<String, String> verify(String query, String botToken, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl");
        if (botToken == null || botToken.isBlank()) {
            throw new MiniAppInitDataException(Reason.UNKNOWN_BOT);
        }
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
        } catch (NumberFormatException | DateTimeException e) {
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
