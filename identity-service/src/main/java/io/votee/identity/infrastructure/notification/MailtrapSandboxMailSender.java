package io.votee.identity.infrastructure.notification;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.MailSender;
import io.votee.identity.domain.model.Email;
import io.votee.identity.infrastructure.config.IdentityProperties;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends mail to a Mailtrap Email Testing Sandbox over HTTPS ({@code votee.identity.mail.provider=mailtrap-sandbox}).
 * Useful in staging and local integration testing with {@code mailtrap} CLI without exposing SMTP credentials.
 */
@Component
@ConditionalOnProperty(name = "votee.identity.mail.provider", havingValue = "mailtrap-sandbox")
class MailtrapSandboxMailSender implements MailSender {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final String apiToken;
    private final String from;

    MailtrapSandboxMailSender(IdentityProperties props, ObjectMapper mapper) {
        var mail = props.mail();
        if (mail.mailtrapApiToken() == null || mail.mailtrapApiToken().isBlank()
                || mail.mailtrapSandboxId() == null || mail.mailtrapSandboxId().isBlank()) {
            throw new IllegalStateException(
                    "votee.identity.mail.mailtrap-api-token and mailtrap-sandbox-id are required for mailtrap-sandbox");
        }
        String base = mail.mailtrapApiUrl().endsWith("/")
                ? mail.mailtrapApiUrl().substring(0, mail.mailtrapApiUrl().length() - 1)
                : mail.mailtrapApiUrl();
        this.endpoint = URI.create(base + "/" + mail.mailtrapSandboxId().trim());
        this.apiToken = mail.mailtrapApiToken().trim();
        this.from = mail.from();
        this.mapper = mapper;
    }

    @Override
    public void sendVerificationCode(Email to, String code, Duration validFor) {
        send(to, "Votee verification code: " + code,
                "Your Votee verification code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. If you did not register, ignore this email.",
                "email-verification");
    }

    @Override
    public void sendPasswordResetCode(Email to, String code, Duration validFor) {
        send(to, "Votee password reset code: " + code,
                "Your Votee password reset code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. If you did not request a password reset, ignore this email.",
                "password-reset");
    }

    @Override
    public void sendLoginOtpCode(Email to, String code, Duration validFor) {
        send(to, "Votee sign-in code: " + code,
                "Your Votee one-time sign-in code is " + code + ". It is valid for " + validFor.toMinutes()
                        + " minutes. Do not share this code with anyone.",
                "login-otp");
    }

    @Override
    public void sendPasswordChangedNotice(Email to) {
        send(to, "Your Votee password was changed",
                "Your Votee account password was just reset and all existing sessions were signed out. "
                        + "If you did not make this change, reset your password immediately.",
                "security-notice");
    }

    private void send(Email to, String subject, String text, String category) {
        Map<String, Object> payload = Map.of(
                "from", Map.of("email", from, "name", "Votee"),
                "to", List.of(Map.of("email", to.value())),
                "subject", subject,
                "text", text,
                "category", category);
        try {
            String json = mapper.writeValueAsString(payload);
            HttpRequest req = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + apiToken)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new IllegalStateException("Mailtrap sandbox send failed with HTTP " + res.statusCode());
            }
        } catch (IOException e) {
            throw new IllegalStateException("could not deliver mail through Mailtrap sandbox", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Mailtrap sandbox send was interrupted", e);
        }
    }
}
