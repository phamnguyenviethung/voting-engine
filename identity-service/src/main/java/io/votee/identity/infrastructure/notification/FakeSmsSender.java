package io.votee.identity.infrastructure.notification;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.SmsSender;
import io.votee.identity.domain.model.PhoneNumber;

/**
 * A stand-in for an SMS provider: writes the message to the log. A real provider plugs in behind the same port;
 * the send limits are enforced before any provider is called.
 */
@Component
@ConditionalOnProperty(name = "votee.identity.sms.provider", havingValue = "fake", matchIfMissing = true)
class FakeSmsSender implements SmsSender {
    private static final Logger log = LoggerFactory.getLogger(FakeSmsSender.class);

    @Override
    public void sendVerificationCode(PhoneNumber to, String code, Duration validFor) {
        log.info("SMS to {}: Votee code {} (valid {} min; fake SMS provider, development only)", to, code, validFor.toMinutes());
    }
}
