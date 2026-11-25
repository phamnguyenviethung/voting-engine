package io.votee.identity.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import org.springframework.stereotype.Component;

import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.domain.model.GuestId;

/**
 * 256-bit refresh tokens, 128-bit guest ids, six-digit codes, SHA-256 for storage (the tokens are high-entropy, so no
 * salt is needed; codes are salted with their challenge id by the caller and protected by the attempt limit).
 */
@Component
class SecureOpaqueTokens implements OpaqueTokens {
    private final SecureRandom random = new SecureRandom();

    @Override
    public String newRefreshToken() {
        return "rt_" + random(32);
    }

    @Override
    public String newGuestId() {
        return GuestId.PREFIX + random(16);
    }

    @Override
    public String newVerificationCode() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    @Override
    public String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String random(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
