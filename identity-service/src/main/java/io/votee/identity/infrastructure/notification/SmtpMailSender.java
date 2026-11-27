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
        send(to, "Votee verification code: " + code,
                "Your Votee verification code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. If you did not register, ignore this email.");
    }

    @Override
    public void sendPasswordResetCode(Email to, String code, Duration validFor) {
        send(to, "Votee password reset code: " + code,
                "Your Votee password reset code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. If you did not request a password reset, ignore this email.");
    }

    @Override
    public void sendLoginOtpCode(Email to, String code, Duration validFor) {
        send(to, "Votee sign-in code: " + code,
                "Your Votee one-time sign-in code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. Do not share this code with anyone.");
    }

    @Override
    public void sendPasswordChangedNotice(Email to) {
        send(to, "Your Votee password was changed",
                "Your Votee account password was just reset and all existing sessions were signed out. "
                        + "If you did not make this change, reset your password immediately.");
    }

    private void send(Email to, String subject, String body) {
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to.value());
        message.setSubject(subject);
        message.setText(body);
        smtp.send(message);
    }
}
