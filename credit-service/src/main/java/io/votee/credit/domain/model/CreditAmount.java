package io.votee.credit.domain.model;

import io.votee.credit.domain.exception.InvalidInputException;

/** A strictly positive number of credits. */
public record CreditAmount(long value) {
    public CreditAmount {
        if (value <= 0) throw new InvalidInputException("amount must be positive");
    }
}
