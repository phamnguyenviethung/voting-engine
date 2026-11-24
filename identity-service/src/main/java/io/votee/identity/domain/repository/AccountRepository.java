package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;

public interface AccountRepository {
    /** Inserts the account; false if the email is already registered (unique index, race-free). */
    boolean insertIfEmailFree(Account account, Instant now);

    Optional<Account> findByEmail(Email email);

    Optional<Account> findById(UUID id);

    void updateAccess(Account account, Instant now);
}
