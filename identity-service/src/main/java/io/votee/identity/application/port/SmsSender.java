package io.votee.identity.application.port;

import java.time.Duration;

import io.votee.identity.domain.model.PhoneNumber;

/** Delivers text messages. Every message costs money, so callers enforce the send limits first. */
public interface SmsSender {
    void sendVerificationCode(PhoneNumber to, String code, Duration validFor);
}
