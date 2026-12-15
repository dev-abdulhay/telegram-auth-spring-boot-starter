package io.github.dev_abdulhay.telegramauth.pin;

/**
 * Slow one-way hash for PINs and unlock codes. The encoded string carries its own
 * algorithm parameters, so changing the algorithm later does not break stored hashes
 * of the same family.
 */
public interface PinHasher {

    String hash(String raw);

    boolean matches(String raw, String encoded);
}
