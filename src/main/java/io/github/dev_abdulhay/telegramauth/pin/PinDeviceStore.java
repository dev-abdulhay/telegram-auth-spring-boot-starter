package io.github.dev_abdulhay.telegramauth.pin;

import java.util.Optional;
import java.util.function.Function;

/** Devices per person with their unlock windows; {@link #update} is atomic per device. */
public interface PinDeviceStore {

    Optional<PinDevice> find(long telegramId, String deviceHash);

    /** As {@link PinStore#update}, for one (person, device) pair; a fresh device when none is stored. */
    <T> T update(long telegramId, String deviceHash, Function<PinDevice, T> change);

    /** Closes the unlock window on every device of this person. */
    void closeAllWindows(long telegramId);
}
