package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * PIN-code settings under {@code telegram.auth.pin}. The PIN belongs to a person
 * (telegram id), not to a bot, so one set of rules covers every bot of the host.
 */
@ConfigurationProperties(prefix = "telegram.auth.pin")
public class PinProperties {

    /** Opt-in switch for the whole feature. */
    private boolean enabled = false;

    /** PIN length in digits, 4..12. */
    private int length = 6;

    /** {@code bcrypt} or {@code argon2}; argon2 needs BouncyCastle on the classpath. */
    private String hash = "bcrypt";

    /** Extra PINs to refuse, on top of the built-in list of popular ones. */
    private List<String> blockedPins = new ArrayList<>();

    /** The unlock window closes after this much inactivity. */
    private Duration idleTimeout = Duration.ofMinutes(15);

    /** The unlock window never lasts longer than this, however active the device is. */
    private Duration maxUnlockWindow = Duration.ofHours(8);

    /** A session the library issued stops being valid this long after it was opened. */
    private Duration sessionTtl = Duration.ofDays(30);

    /** Wrong PINs in a row that trigger each lock step. */
    private int attemptsPerStep = 5;

    /** Lock length per step; one more step past the list locks the PIN until an admin unlocks it. */
    private List<Duration> lockDurations = new ArrayList<>(List.of(Duration.ofHours(1), Duration.ofDays(1)));

    /** Digits in a one-time unlock code. */
    private int unlockCodeLength = 8;

    private Duration unlockCodeTtl = Duration.ofMinutes(15);

    /** Wrong guesses one unlock code survives before it is burnt. */
    private int unlockCodeMaxAttempts = 5;

    /** Cron for the purge of expired sessions. */
    private String cleanupCron = "0 17 * * * *";

    private Filter filter = new Filter();

    public static class Filter {

        /** Registers {@link PinGateFilter}; also needs a {@link PinSidResolver} bean. */
        private boolean enabled = false;

        /** Ant-style paths the filter guards. */
        private List<String> paths = new ArrayList<>(List.of("/api/**"));

        /** Ant-style paths never guarded, e.g. the PIN endpoints themselves. */
        private List<String> excludePaths = new ArrayList<>();

        /** Request header carrying the device id. */
        private String deviceHeader = "X-Device-Id";

        /** Cookie carrying the device id when the header is absent. */
        private String deviceCookie = "tg_device";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public List<String> getPaths() { return paths; }
        public void setPaths(List<String> paths) { this.paths = paths; }
        public List<String> getExcludePaths() { return excludePaths; }
        public void setExcludePaths(List<String> excludePaths) { this.excludePaths = excludePaths; }
        public String getDeviceHeader() { return deviceHeader; }
        public void setDeviceHeader(String deviceHeader) { this.deviceHeader = deviceHeader; }
        public String getDeviceCookie() { return deviceCookie; }
        public void setDeviceCookie(String deviceCookie) { this.deviceCookie = deviceCookie; }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getLength() { return length; }
    public void setLength(int length) { this.length = length; }
    public String getHash() { return hash; }
    public void setHash(String hash) { this.hash = hash; }
    public List<String> getBlockedPins() { return blockedPins; }
    public void setBlockedPins(List<String> blockedPins) { this.blockedPins = blockedPins; }
    public Duration getIdleTimeout() { return idleTimeout; }
    public void setIdleTimeout(Duration idleTimeout) { this.idleTimeout = idleTimeout; }
    public Duration getMaxUnlockWindow() { return maxUnlockWindow; }
    public void setMaxUnlockWindow(Duration maxUnlockWindow) { this.maxUnlockWindow = maxUnlockWindow; }
    public Duration getSessionTtl() { return sessionTtl; }
    public void setSessionTtl(Duration sessionTtl) { this.sessionTtl = sessionTtl; }
    public int getAttemptsPerStep() { return attemptsPerStep; }
    public void setAttemptsPerStep(int attemptsPerStep) { this.attemptsPerStep = attemptsPerStep; }
    public List<Duration> getLockDurations() { return lockDurations; }
    public void setLockDurations(List<Duration> lockDurations) { this.lockDurations = lockDurations; }
    public int getUnlockCodeLength() { return unlockCodeLength; }
    public void setUnlockCodeLength(int unlockCodeLength) { this.unlockCodeLength = unlockCodeLength; }
    public Duration getUnlockCodeTtl() { return unlockCodeTtl; }
    public void setUnlockCodeTtl(Duration unlockCodeTtl) { this.unlockCodeTtl = unlockCodeTtl; }
    public int getUnlockCodeMaxAttempts() { return unlockCodeMaxAttempts; }
    public void setUnlockCodeMaxAttempts(int unlockCodeMaxAttempts) { this.unlockCodeMaxAttempts = unlockCodeMaxAttempts; }
    public String getCleanupCron() { return cleanupCron; }
    public void setCleanupCron(String cleanupCron) { this.cleanupCron = cleanupCron; }
    public Filter getFilter() { return filter; }
    public void setFilter(Filter filter) { this.filter = filter; }

    /**
     * Fails fast on settings that would make the PIN weaker than intended or the
     * service misbehave.
     *
     * @throws IllegalStateException naming the offending property key
     */
    public void validate() {
        if (length < 4 || length > 12) {
            throw new IllegalStateException("telegram.auth.pin.length must be 4..12, was " + length);
        }
        if (!"bcrypt".equalsIgnoreCase(hash) && !"argon2".equalsIgnoreCase(hash)) {
            throw new IllegalStateException("telegram.auth.pin.hash must be bcrypt or argon2, was " + hash);
        }
        requirePositive(idleTimeout, "idle-timeout");
        requirePositive(maxUnlockWindow, "max-unlock-window");
        requirePositive(sessionTtl, "session-ttl");
        requirePositive(unlockCodeTtl, "unlock-code-ttl");
        if (attemptsPerStep < 1) {
            throw new IllegalStateException("telegram.auth.pin.attempts-per-step must be >= 1");
        }
        if (lockDurations == null) {
            throw new IllegalStateException("telegram.auth.pin.lock-durations must not be null");
        }
        for (Duration d : lockDurations) {
            requirePositive(d, "lock-durations");
        }
        if (unlockCodeLength < 6 || unlockCodeLength > 12) {
            throw new IllegalStateException("telegram.auth.pin.unlock-code-length must be 6..12");
        }
        if (unlockCodeMaxAttempts < 1) {
            throw new IllegalStateException("telegram.auth.pin.unlock-code-max-attempts must be >= 1");
        }
    }

    private static void requirePositive(Duration d, String key) {
        if (d == null || d.isZero() || d.isNegative()) {
            throw new IllegalStateException("telegram.auth.pin." + key + " must be > 0, was " + d);
        }
    }
}
