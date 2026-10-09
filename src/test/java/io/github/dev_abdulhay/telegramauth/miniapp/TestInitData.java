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
