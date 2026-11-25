package io.votee.identity.infrastructure.notification;

import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.MailSender;
import io.votee.identity.domain.model.Email;
import io.votee.identity.infrastructure.config.IdentityProperties;

/** Sends mail through the SMTP server in {@code spring.mail.*} (Mailpit in the local stack). */
@Component
@ConditionalOnProperty(name = "votee.identity.mail.provider", havingValue = "smtp")
class SmtpMailSender implements MailSender {
    private final JavaMailSender smtp;
    private final String from;

    SmtpMailSender(JavaMailSender smtp, IdentityProperties props) {
        this.smtp = smtp;
        this.from = props.mail().from();
    }

    @Override
    public void sendVerificationCode(Email to, String code, Duration validFor) {
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to.value());
        message.setSubject("Votee verification code: " + code);
        message.setText("Your Votee verification code is " + code + ". It is valid for " + validFor.toMinutes()
                + " minutes. If you did not register, ignore this email.");
        smtp.send(message);
    }
}
