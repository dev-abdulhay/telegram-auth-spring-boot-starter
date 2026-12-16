package io.github.dev_abdulhay.telegramauth.config;

import io.github.dev_abdulhay.telegramauth.bot.TelegramBotLifecycle;
import io.github.dev_abdulhay.telegramauth.bot.TelegramBotModule;
import io.github.dev_abdulhay.telegramauth.flow.DefaultAuthFlow;
import io.github.dev_abdulhay.telegramauth.miniapp.InMemoryInitDataReplayStore;
import io.github.dev_abdulhay.telegramauth.miniapp.InitDataReplayStore;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/**
 * Activates the starter when {@code telegram.auth.enabled=true}. Registers only
 * type-agnostic infrastructure; per-type beans (entities, repositories,
 * services, controllers, {@code TelegramBotModule}) are declared by the host.
 */
// Names, not class literals: Spring Boot 4 moved both classes to new modules and
// packages, and a literal of either version breaks the build or the startup on the
// other. A name that is not on the classpath is ignored. First pair: Boot 3, second: Boot 4.
@AutoConfiguration(afterName = {
        "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
        "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
        "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration"})
@ConditionalOnProperty(prefix = "telegram.auth", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(TelegramAuthProperties.class)
@EnableScheduling
public class TelegramAuthAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TokenGenerator telegramAuthTokenGenerator() {
        return new TokenGenerator();
    }

    @Bean
    @ConditionalOnMissingBean
    public TelegramBotLifecycle telegramBotLifecycle(ObjectProvider<TelegramBotModule> modules) {
        return new TelegramBotLifecycle(modules);
    }

    /**
     * Flow options bound from {@code telegram.auth.flow}, so an operator can tune
     * the confirmation steps without a rebuild. Inject it into the host's
     * {@code DefaultAuthFlow} bean; a host with several user types resolves the
     * named groups itself via
     * {@code properties.getFlows().get(name).toOptions(properties.getFlow())}.
     * Declaring an {@code Options} bean of your own replaces this entirely.
     */
    @Bean
    @ConditionalOnMissingBean
    public DefaultAuthFlow.Options telegramAuthFlowOptions(TelegramAuthProperties properties) {
        return properties.getFlow().toOptions();
    }

    /**
     * Claims redeemed Mini App initData so it cannot log in twice. Per-instance
     * only — when several instances serve {@code /miniapp}, declare your own shared
     * {@link InitDataReplayStore} bean whose claim is atomic (e.g. Redis {@code SET NX}).
     */
    @Bean
    @ConditionalOnMissingBean
    public InitDataReplayStore telegramAuthInitDataReplayStore() {
        return new InMemoryInitDataReplayStore(Clock.systemUTC());
    }
}
