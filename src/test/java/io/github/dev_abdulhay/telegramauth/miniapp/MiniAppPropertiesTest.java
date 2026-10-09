package io.github.dev_abdulhay.telegramauth.miniapp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    @Test
    void nonPositiveDurationsAndConcurrencyAreRejected() {
        TelegramMiniAppProperties p = new TelegramMiniAppProperties();
        assertThatThrownBy(() -> p.setLoginTtl(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("login-ttl");
        assertThatThrownBy(() -> p.setRequestTtl(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("request-ttl");
        assertThatThrownBy(() -> p.setPhoneWaitMaxTimeout(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("phone-wait-max-timeout");
        assertThatThrownBy(() -> p.setPhoneWaitMaxTimeout(Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("phone-wait-max-timeout");
        assertThatThrownBy(() -> p.setPhoneWaitMaxConcurrent(0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("phone-wait-max-concurrent");
    }

    @Test
    void anInvalidBoundValueFailsStartup() {
        runner.withPropertyValues("telegram.mini-app.phone-wait-max-timeout=0s")
                .run(ctx -> assertThat(ctx).hasFailed());
        runner.withPropertyValues("telegram.mini-app.phone-wait-max-concurrent=0")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
