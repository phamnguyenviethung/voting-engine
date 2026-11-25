package io.votee.identity.application.port;

import java.time.Duration;

import io.votee.identity.domain.model.Email;

/** Delivers mail to an account's mailbox. */
public interface MailSender {
    void sendVerificationCode(Email to, String code, Duration validFor);
}
