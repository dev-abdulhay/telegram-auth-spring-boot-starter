package com.example.demo;

import io.github.dev_abdulhay.telegramauth.pin.JpaPinAuditLog;
import io.github.dev_abdulhay.telegramauth.pin.JpaPinDeviceStore;
import io.github.dev_abdulhay.telegramauth.pin.JpaPinSessionStore;
import io.github.dev_abdulhay.telegramauth.pin.JpaPinStore;
import io.github.dev_abdulhay.telegramauth.pin.PinAuditLog;
import io.github.dev_abdulhay.telegramauth.pin.PinDeviceStore;
import io.github.dev_abdulhay.telegramauth.pin.PinSessionStore;
import io.github.dev_abdulhay.telegramauth.pin.PinStore;
import io.github.dev_abdulhay.telegramauth.pin.PinStoresContract;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store contract against H2. Built with plain {@code new}, the way a host does;
 * see {@link JpaManagedBotStoreTest} for why this is a full {@code @SpringBootTest}.
 */
@SpringBootTest(classes = DemoApp.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "telegram.auth.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:pinstores;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect"
})
class JpaPinStoresTest extends PinStoresContract {

    @Autowired DemoPinUserRepository userRepo;
    @Autowired DemoPinDeviceRepository deviceRepo;
    @Autowired DemoPinSessionRepository sessionRepo;
    @Autowired DemoPinAuditEntryRepository auditRepo;
    @Autowired PlatformTransactionManager txManager;

    private PinStore pins;
    private PinDeviceStore devices;
    private PinSessionStore sessions;
    private PinAuditLog audit;

    @BeforeEach
    void setUp() {
        userRepo.deleteAll();
        deviceRepo.deleteAll();
        sessionRepo.deleteAll();
        auditRepo.deleteAll();
        pins = new JpaPinStore<>(userRepo, DemoPinUser::new, txManager);
        devices = new JpaPinDeviceStore<>(deviceRepo, DemoPinDevice::new, txManager);
        sessions = new JpaPinSessionStore<>(sessionRepo, DemoPinSession::new, txManager);
        audit = new JpaPinAuditLog<>(auditRepo, DemoPinAuditEntry::new);
    }

    /**
     * Another request inserts the person's first PIN between this update's locked read
     * (which found no row and so locked nothing) and its write. The write must fail and
     * retry against that row, not merge over it.
     */
    @Test
    void aRowInsertedMidUpdateIsNotOverwritten() throws Exception {
        ExecutorService other = Executors.newSingleThreadExecutor();
        AtomicBoolean firstPass = new AtomicBoolean(true);
        try {
            Boolean took = pins.update(5L, r -> {
                if (firstPass.getAndSet(false)) {
                    try {
                        other.submit(() -> pins.update(5L, o -> {
                            o.setPinHash("theirs");
                            return null;
                        })).get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                if (r.hasPin()) return false;
                r.setPinHash("mine");
                return true;
            });
            assertThat(took).isFalse();
            assertThat(pins.find(5L).orElseThrow().getPinHash()).isEqualTo("theirs");
        } finally {
            other.shutdownNow();
        }
    }

    @Override protected PinStore pins() { return pins; }
    @Override protected PinDeviceStore devices() { return devices; }
    @Override protected PinSessionStore sessions() { return sessions; }
    @Override protected PinAuditLog audit() { return audit; }
}
