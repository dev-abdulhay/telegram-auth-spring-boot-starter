package io.github.dev_abdulhay.telegramauth.pin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Refuses PINs that are easy to guess: wrong length, non-digits, one repeated digit,
 * a straight run up or down, or a popular PIN.
 */
public final class PinRules {

    /** Popular PINs that are neither one repeated digit nor a straight run. */
    private static final List<String> POPULAR = List.of(
            "1212", "1122", "1313", "2000", "2001", "2020", "6969", "1004", "4321", "1010",
            "121212", "112233", "123123", "111222", "159753", "147258", "102030", "101010",
            "696969", "789456", "131313", "123321", "654123", "520520", "100200", "112211",
            "147852", "159357", "252525", "202020");

    private final int length;
    private final Set<String> blocked;

    public PinRules(int length, List<String> extraBlocked) {
        this.length = length;
        this.blocked = new HashSet<>(POPULAR);
        if (extraBlocked != null) {
            this.blocked.addAll(extraBlocked);
        }
    }

    /** @throws PinException {@link PinError#PIN_WEAK} when the PIN breaks a rule */
    public void check(String pin) {
        if (!isAcceptable(pin)) {
            throw new PinException(PinError.PIN_WEAK);
        }
    }

    public boolean isAcceptable(String pin) {
        return isDigits(pin, length) && !allSame(pin) && !straightRun(pin, 1) && !straightRun(pin, -1) && !blocked.contains(pin);
    }

    /** Whether {@code s} is a string of exactly {@code length} ASCII digits. */
    static boolean isDigits(String s, int length) {
        if (s == null || s.length() != length) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean allSame(String pin) {
        for (int i = 1; i < pin.length(); i++) {
            if (pin.charAt(i) != pin.charAt(0)) return false;
        }
        return true;
    }

    /** Each digit is the previous plus {@code step}, wrapping 9→0 (so 890123 counts too). */
    private static boolean straightRun(String pin, int step) {
        for (int i = 1; i < pin.length(); i++) {
            int expected = Math.floorMod(pin.charAt(i - 1) - '0' + step, 10);
            if (pin.charAt(i) - '0' != expected) return false;
        }
        return true;
    }
}
