package io.votee.identity.application.port;

import java.time.Duration;

import io.votee.identity.domain.model.Email;

/** Delivers mail to an account's mailbox. */
public interface MailSender {
    void sendVerificationCode(Email to, String code, Duration validFor);

    default void sendPasswordResetCode(Email to, String code, Duration validFor) {
        sendVerificationCode(to, code, validFor);
    }

    default void sendLoginOtpCode(Email to, String code, Duration validFor) {
        sendVerificationCode(to, code, validFor);
    }

    default void sendPasswordChangedNotice(Email to) {
        // optional security notification; concrete mailers override this
    }
}
