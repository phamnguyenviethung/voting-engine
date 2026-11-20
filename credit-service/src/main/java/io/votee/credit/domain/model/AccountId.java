package io.votee.credit.domain.model;

import java.util.Optional;

import io.votee.credit.domain.exception.InvalidInputException;

/** Owner of a credit balance (the Voting Core actor id). */
public record AccountId(String value) {
    public static final int MAX_LENGTH = 128;

    public AccountId {
        if (value == null || value.isBlank() || value.length() > MAX_LENGTH)
            throw new InvalidInputException("account id must be 1-" + MAX_LENGTH + " characters");
    }

    /** For lookups: an invalid id can never own an account, so it simply matches nothing. */
    public static Optional<AccountId> tryParse(String value) {
        try {
            return Optional.of(new AccountId(value));
        } catch (InvalidInputException e) {
            return Optional.empty();
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
