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
