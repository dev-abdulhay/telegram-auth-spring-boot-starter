package io.github.dev_abdulhay.telegramauth.pin;

import io.github.dev_abdulhay.telegramauth.config.TelegramAuthAutoConfiguration;
import io.github.dev_abdulhay.telegramauth.security.TokenGenerator;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

/**
 * Wires the PIN layer when {@code telegram.auth.pin.enabled=true}. Every store defaults
 * to an in-memory one (single instance, lost on restart); declare the JPA stores for
 * production. Declare an {@link UnlockPolicy} bean to allow admin unlock codes at all.
 */
@AutoConfiguration(after = TelegramAuthAutoConfiguration.class)
@ConditionalOnProperty(prefix = "telegram.auth.pin", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(PinProperties.class)
@EnableScheduling
public class TelegramPinAutoConfiguration {

    /** Fails startup on invalid settings even when the host builds its own {@link PinService}. */
    @Bean
    public InitializingBean pinPropertiesValidation(PinProperties properties) {
        return properties::validate;
    }

    @Bean
    @ConditionalOnMissingBean
    public PinHasher pinHasher(PinProperties properties) {
        return SpringCryptoPinHasher.of(properties.getHash());
    }

    @Bean
    @ConditionalOnMissingBean
    public PinStore pinStore() {
        return new InMemoryPinStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public PinDeviceStore pinDeviceStore() {
        return new InMemoryPinDeviceStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public PinSessionStore pinSessionStore() {
        return new InMemoryPinSessionStore();
    }

    @Bean
    @ConditionalOnMissingBean
    public PinAuditLog pinAuditLog() {
        return new InMemoryPinAuditLog();
    }

    @Bean
    @ConditionalOnMissingBean
    public PinService pinService(PinStore pins, PinDeviceStore devices, PinSessionStore sessions,
                                 PinAuditLog audit, ObjectProvider<UnlockPolicy> policy, PinHasher hasher,
                                 PinProperties properties, ObjectProvider<TokenGenerator> tokens,
                                 ObjectProvider<Clock> clock) {
        return new PinService(pins, devices, sessions, audit, policy.getIfAvailable(() -> UnlockPolicy.DENY_ALL),
                hasher, properties, tokens.getIfAvailable(TokenGenerator::new),
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "telegram.auth.pin.filter", name = "enabled", havingValue = "true")
    static class FilterConfiguration {

        @Bean
        @ConditionalOnBean(PinSidResolver.class)
        public FilterRegistrationBean<PinGateFilter> pinGateFilter(PinService service, PinSidResolver resolver,
                                                                   PinProperties properties) {
            FilterRegistrationBean<PinGateFilter> reg =
                    new FilterRegistrationBean<>(new PinGateFilter(service, resolver, properties.getFilter()));
            reg.setName("pinGateFilter");
            return reg;
        }

        /** A switched-on filter without a resolver would silently guard nothing; fail instead. */
        @Bean
        @ConditionalOnMissingBean(PinSidResolver.class)
        public InitializingBean pinGateFilterNeedsResolver() {
            return () -> {
                throw new IllegalStateException("telegram.auth.pin.filter.enabled=true needs a PinSidResolver bean "
                        + "that reads the sid from your token");
            };
        }
    }
}
