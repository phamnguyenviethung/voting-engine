package io.votee.identity.infrastructure.notification;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.MailSender;
import io.votee.identity.domain.model.Email;

/** Development default: writes the code to the log instead of sending mail. Never for a deployment. */
@Component
@ConditionalOnProperty(name = "votee.identity.mail.provider", havingValue = "log", matchIfMissing = true)
class LoggingMailSender implements MailSender {
    private static final Logger log = LoggerFactory.getLogger(LoggingMailSender.class);

    @Override
    public void sendVerificationCode(Email to, String code, Duration validFor) {
        log.info("verification code for {}: {} (valid {} min; mail provider 'log', development only)", to, code, validFor.toMinutes());
    }
}
