package io.votee.identity.domain.model;

import java.nio.charset.StandardCharsets;

import io.votee.identity.domain.exception.InvalidInputException;

/**
 * A password as typed. The policy is a minimum length and bcrypt's 72-byte input limit, which
 * would otherwise silently ignore the tail of a long password.
 */
public record RawPassword(String value) {
    public static final int MIN_LENGTH = 10;
    public static final int MAX_BYTES = 72;

    public RawPassword {
        if (value == null || value.length() < MIN_LENGTH) {
            throw new InvalidInputException("password must be at least " + MIN_LENGTH + " characters");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new InvalidInputException("password must be at most " + MAX_BYTES + " bytes");
        }
    }

    @Override
    public String toString() {
        return "RawPassword[****]";
    }
}
