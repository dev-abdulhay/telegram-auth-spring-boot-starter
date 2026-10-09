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
import static org.assertj.core.api.Assertions.assertThatCode;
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
        assertThatCode(() -> at(KNOWN_AUTH_DATE + 3600).validateInitData(KNOWN, KNOWN_TOKEN, HOUR))
                .doesNotThrowAnyException(); // exactly ttl is fine
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE - 31).validateInitData(KNOWN, KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.EXPIRED);
        assertThatCode(() -> at(KNOWN_AUTH_DATE - 29).validateInitData(KNOWN, KNOWN_TOKEN, HOUR))
                .doesNotThrowAnyException(); // inside the 30s skew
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

    @Test
    void blankOrNullBotTokenIsUnknownBot() {
        MiniAppInitDataValidator v = at(KNOWN_AUTH_DATE);
        assertThat(reasonOf(() -> v.validateInitData(KNOWN, "", HOUR))).isEqualTo(Reason.UNKNOWN_BOT);
        assertThat(reasonOf(() -> v.validateInitData(KNOWN, " ", HOUR))).isEqualTo(Reason.UNKNOWN_BOT);
        assertThat(reasonOf(() -> v.validateInitData(KNOWN, null, HOUR))).isEqualTo(Reason.UNKNOWN_BOT);
    }

    @Test
    void signedAuthDateOutOfRangeNonNumericOrMissingIsMalformed() {
        for (String authDate : new String[] {"100000000000000000", "abc"}) {
            Map<String, String> f = new LinkedHashMap<>();
            f.put("user", "{\"id\":7}");
            f.put("auth_date", authDate);
            String signed = TestInitData.sign(f, TestInitData.TOKEN);
            assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(signed, TestInitData.TOKEN, HOUR)))
                    .isEqualTo(Reason.MALFORMED);
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("user", "{\"id\":7}");
        String signed = TestInitData.sign(f, TestInitData.TOKEN);
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData(signed, TestInitData.TOKEN, HOUR)))
                .isEqualTo(Reason.MALFORMED);
    }

    @Test
    void badPercentEscapeIsMalformed() {
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateInitData("a=%zz&hash=00", KNOWN_TOKEN, HOUR)))
                .isEqualTo(Reason.MALFORMED);
    }

    @Test
    void uppercaseHexHashIsAccepted() {
        String upper = KNOWN.replace(KNOWN_HASH, KNOWN_HASH.toUpperCase());
        assertThatCode(() -> at(KNOWN_AUTH_DATE).validateInitData(upper, KNOWN_TOKEN, HOUR))
                .doesNotThrowAnyException();
    }

    @Test
    void contactWithoutPhoneIsMalformed() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("contact", "{\"user_id\":42,\"first_name\":\"Ali\"}");
        f.put("auth_date", String.valueOf(KNOWN_AUTH_DATE));
        String signed = TestInitData.sign(f, TestInitData.TOKEN);
        assertThat(reasonOf(() -> at(KNOWN_AUTH_DATE).validateContact(signed, TestInitData.TOKEN, HOUR)))
                .isEqualTo(Reason.MALFORMED);
    }
}
