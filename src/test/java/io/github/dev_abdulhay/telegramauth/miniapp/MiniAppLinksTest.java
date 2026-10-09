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
