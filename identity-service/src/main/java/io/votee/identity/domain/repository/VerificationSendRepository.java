package io.votee.identity.domain.repository;

import java.time.LocalDate;

/** Counters of verification codes sent per scope and day (an account, a target, the SMS budget). */
public interface VerificationSendRepository {
    /** Adds one send to the scope's counter for the day unless that would exceed {@code limit}; false then. */
    boolean claim(String scopeKey, LocalDate day, int limit);
}
