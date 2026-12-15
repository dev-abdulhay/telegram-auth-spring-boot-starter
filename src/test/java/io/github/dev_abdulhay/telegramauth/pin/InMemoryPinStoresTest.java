package io.github.dev_abdulhay.telegramauth.pin;

class InMemoryPinStoresTest extends PinStoresContract {

    private final PinStore pins = new InMemoryPinStore();
    private final PinDeviceStore devices = new InMemoryPinDeviceStore();
    private final PinSessionStore sessions = new InMemoryPinSessionStore();
    private final PinAuditLog audit = new InMemoryPinAuditLog();

    @Override protected PinStore pins() { return pins; }
    @Override protected PinDeviceStore devices() { return devices; }
    @Override protected PinSessionStore sessions() { return sessions; }
    @Override protected PinAuditLog audit() { return audit; }
}
