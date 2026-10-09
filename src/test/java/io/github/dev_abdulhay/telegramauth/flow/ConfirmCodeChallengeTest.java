package io.github.dev_abdulhay.telegramauth.flow;

import io.github.dev_abdulhay.telegramauth.security.ConfirmCode;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    @Test
    void moreChoicesThanTwoDigitCodesIsRejectedInsteadOfLoopingForever() {
        assertThat(ConfirmCodeChallenge.choices(42, 100)).hasSize(100);
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () ->
                assertThatThrownBy(() -> ConfirmCodeChallenge.choices(42, 101))
                        .isInstanceOf(IllegalArgumentException.class));
    }
}
