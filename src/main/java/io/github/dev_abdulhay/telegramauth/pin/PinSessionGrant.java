package io.github.dev_abdulhay.telegramauth.pin;

/**
 * Returned by {@link PinService#openSession}: put {@code sid} into the token you issue
 * (e.g. a {@code sid} JWT claim) and send {@code pinSet} to the client so it knows
 * whether to show "set a PIN" or "enter your PIN".
 */
public record PinSessionGrant(String sid, boolean pinSet) {
}
