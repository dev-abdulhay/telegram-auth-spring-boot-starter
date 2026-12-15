package io.github.dev_abdulhay.telegramauth.pin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import static org.assertj.core.api.Assertions.assertThat;

class TelegramPinAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TelegramPinAutoConfiguration.class));

    private final WebApplicationContextRunner web = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TelegramPinAutoConfiguration.class));

    @Test
    void offByDefault() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(PinService.class));
    }

    @Test
    void wiresInMemoryStoresAndDenyAllPolicy() {
        runner.withPropertyValues("telegram.auth.pin.enabled=true").run(ctx -> {
            assertThat(ctx).hasSingleBean(PinService.class);
            assertThat(ctx.getBean(PinStore.class)).isInstanceOf(InMemoryPinStore.class);
            assertThat(ctx.getBean(PinSessionStore.class)).isInstanceOf(InMemoryPinSessionStore.class);
            assertThat(ctx.getBean(PinHasher.class)).isInstanceOf(SpringCryptoPinHasher.class);
            assertThat(ctx).doesNotHaveBean(UnlockPolicy.class);
        });
    }

    @Test
    void hostStoresReplaceTheDefaults() {
        PinStore mine = new InMemoryPinStore();
        runner.withPropertyValues("telegram.auth.pin.enabled=true")
                .withBean(PinStore.class, () -> mine)
                .run(ctx -> assertThat(ctx.getBean(PinStore.class)).isSameAs(mine));
    }

    @Test
    void invalidSettingsFailStartup() {
        runner.withPropertyValues("telegram.auth.pin.enabled=true", "telegram.auth.pin.length=20")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure()
                        .hasStackTraceContaining("telegram.auth.pin.length"));
    }

    @Test
    void argon2WithoutBouncyCastleFailsWithAHint() {
        runner.withPropertyValues("telegram.auth.pin.enabled=true", "telegram.auth.pin.hash=argon2")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("bcprov"));
    }

    @Test
    void filterNeedsBothTheSwitchAndAResolver() {
        web.withPropertyValues("telegram.auth.pin.enabled=true")
                .withBean(PinSidResolver.class, () -> r -> null)
                .run(ctx -> assertThat(ctx).doesNotHaveBean(FilterRegistrationBean.class));

        web.withPropertyValues("telegram.auth.pin.enabled=true", "telegram.auth.pin.filter.enabled=true")
                .withBean(PinSidResolver.class, () -> r -> null)
                .run(ctx -> assertThat(ctx).hasSingleBean(FilterRegistrationBean.class));

        web.withPropertyValues("telegram.auth.pin.enabled=true", "telegram.auth.pin.filter.enabled=true")
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasStackTraceContaining("PinSidResolver"));
    }
}
