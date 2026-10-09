package io.github.dev_abdulhay.telegramauth.miniapp;

import io.github.dev_abdulhay.telegramauth.service.AuthEvent;
import io.github.dev_abdulhay.telegramauth.service.AuthEventBus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Same after-commit rule as {@code AbstractSessionService#publishAfterCommit}, for non-session keys. */
final class MiniAppEvents {

    private MiniAppEvents() {
    }

    static void publishAfterCommit(AuthEventBus bus, String key, AuthEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    bus.publish(key, event);
                }
            });
        } else {
            bus.publish(key, event);
        }
    }
}
