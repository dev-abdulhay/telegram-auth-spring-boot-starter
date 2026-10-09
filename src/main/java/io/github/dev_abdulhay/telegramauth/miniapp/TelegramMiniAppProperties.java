package io.github.dev_abdulhay.telegramauth.miniapp;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Mini App layer settings ({@code telegram.mini-app.*}). Everything is off until {@code enabled=true}. */
@ConfigurationProperties(prefix = "telegram.mini-app")
public class TelegramMiniAppProperties {

    /** Opt-in switch for the whole Mini App layer. */
    private boolean enabled = false;

    /** Mini App short name from BotFather; without it {@code miniAppLink} is {@code null}. */
    private String appName;

    /** Max age of initData for {@code /miniapp/session} and {@code /miniapp/claim[/confirm]}. */
    private Duration loginTtl = Duration.ofHours(1);

    /** Max age of initData for {@code /miniapp/me}, {@code /miniapp/phone} and {@code /miniapp/phone/wait}. */
    private Duration requestTtl = Duration.ofHours(24);

    /** Create a user from a bot contact even when they never signed in before. */
    private boolean createUserOnContact = false;

    /** Upper bound for {@code /miniapp/phone/wait?timeout=}. */
    private Duration phoneWaitMaxTimeout = Duration.ofSeconds(30);

    /** Concurrent {@code /miniapp/phone/wait} requests allowed per user; more get {@code 429}. */
    private int phoneWaitMaxConcurrent = 3;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getAppName() { return appName; }
    public void setAppName(String appName) { this.appName = appName; }
    public Duration getLoginTtl() { return loginTtl; }
    public void setLoginTtl(Duration loginTtl) { this.loginTtl = loginTtl; }
    public Duration getRequestTtl() { return requestTtl; }
    public void setRequestTtl(Duration requestTtl) { this.requestTtl = requestTtl; }
    public boolean isCreateUserOnContact() { return createUserOnContact; }
    public void setCreateUserOnContact(boolean createUserOnContact) { this.createUserOnContact = createUserOnContact; }
    public Duration getPhoneWaitMaxTimeout() { return phoneWaitMaxTimeout; }
    public void setPhoneWaitMaxTimeout(Duration phoneWaitMaxTimeout) { this.phoneWaitMaxTimeout = phoneWaitMaxTimeout; }
    public int getPhoneWaitMaxConcurrent() { return phoneWaitMaxConcurrent; }
    public void setPhoneWaitMaxConcurrent(int phoneWaitMaxConcurrent) { this.phoneWaitMaxConcurrent = phoneWaitMaxConcurrent; }
}
