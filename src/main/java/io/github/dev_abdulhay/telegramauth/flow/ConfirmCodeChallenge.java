package io.github.dev_abdulhay.telegramauth.flow;

import io.github.dev_abdulhay.telegramauth.security.ConfirmCodeGenerator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The number-matching check shared by the bot flow and the Mini App: the code a
 * session's browser shows, the candidate numbers offered to the user, and the
 * comparison. Keeping it in one place is what stops the two entry points from
 * drifting apart.
 */
public final class ConfirmCodeChallenge {

    private final ConfirmCodeGenerator generator;

    public ConfirmCodeChallenge(ConfirmCodeGenerator generator) {
        this.generator = Objects.requireNonNull(generator, "generator");
    }

    public int codeFor(String tokenHash) {
        return generator.codeFor(tokenHash);
    }

    public boolean check(String tokenHash, int guess) {
        return guess == generator.codeFor(tokenHash);
    }

    public List<Integer> choices(String tokenHash, int count) {
        return choices(codeFor(tokenHash), count);
    }

    /**
     * The real code plus distinct decoys, shuffled. Cryptographic randomness is
     * pointless here — an attacker can compute the real code from the link either
     * way; what matters is that the set contains it exactly once so a correct pick
     * proves nothing but having read the browser.
     *
     * @throws IllegalArgumentException when {@code count} exceeds the 100 two-digit codes
     */
    public static List<Integer> choices(int realCode, int count) {
        if (count > 100) {
            throw new IllegalArgumentException("at most 100 distinct choices exist, asked for " + count);
        }
        LinkedHashSet<Integer> choices = new LinkedHashSet<>();
        choices.add(realCode);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        while (choices.size() < count) {
            choices.add(rnd.nextInt(100));
        }
        List<Integer> shuffled = new ArrayList<>(choices);
        Collections.shuffle(shuffled, rnd);
        return shuffled;
    }
}
