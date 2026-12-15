package io.github.dev_abdulhay.telegramauth.pin;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** {@link PinHasher} on Spring Security's bcrypt or argon2 encoder. */
public final class SpringCryptoPinHasher implements PinHasher {

    private final PasswordEncoder encoder;

    public SpringCryptoPinHasher(PasswordEncoder encoder) {
        this.encoder = encoder;
    }

    /**
     * @param algorithm {@code bcrypt} or {@code argon2}
     * @throws IllegalStateException for argon2 without BouncyCastle on the classpath
     */
    public static SpringCryptoPinHasher of(String algorithm) {
        if ("argon2".equalsIgnoreCase(algorithm)) {
            try {
                Class.forName("org.bouncycastle.crypto.params.Argon2Parameters");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("telegram.auth.pin.hash=argon2 needs org.bouncycastle:bcprov-jdk18on "
                        + "on the classpath; add it or use bcrypt");
            }
            return new SpringCryptoPinHasher(Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());
        }
        return new SpringCryptoPinHasher(new BCryptPasswordEncoder());
    }

    @Override
    public String hash(String raw) {
        return encoder.encode(raw);
    }

    @Override
    public boolean matches(String raw, String encoded) {
        return raw != null && encoded != null && encoder.matches(raw, encoded);
    }
}
