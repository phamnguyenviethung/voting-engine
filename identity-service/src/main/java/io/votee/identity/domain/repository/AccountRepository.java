package io.votee.identity.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Email;
import io.votee.identity.domain.model.PhoneNumber;

public interface AccountRepository {
    /** Inserts the account; false if its canonical email is already registered (unique index, race-free). */
    boolean insertIfEmailFree(Account account, Instant now);

    /**
     * Deletes an account registered for this mailbox before {@code createdBefore} that never verified it, so an
     * unproven registration cannot hold a mailbox hostage. Such an account never logged in, voted or paid.
     */
    void deleteUnverified(Email email, Instant createdBefore);

    /** Finds the account by the mailbox the address reaches (its canonical form). */
    Optional<Account> findByEmail(Email email);

    Optional<Account> findById(UUID id);

    /** Reads the account and locks its row until the transaction ends; serializes code sends per account. */
    Optional<Account> lockById(UUID id);

    void updateAccess(Account account, Instant now);

    /** Records the email as verified; a no-op if it already is. */
    void markEmailVerified(UUID id, Instant now);

    /**
     * Claims one login attempt before the password is checked, so parallel guesses cannot exceed the limit.
     * The attempt that reaches {@code maxAttempts} also locks the account until {@code lockUntil}; a lock that
     * has passed starts a new count. False while the account is locked.
     */
    boolean claimLoginAttempt(UUID id, int maxAttempts, Instant now, Instant lockUntil);

    /** A successful login clears the count and any lock. */
    void clearLoginAttempts(UUID id);

    /**
     * True if no other account holds the phone and no other account released it after {@code releasedAfter}.
     */
    boolean phoneAvailable(PhoneNumber phone, UUID accountId, Instant releasedAfter);

    /**
     * Stores the account's phone and level if the phone is still available to it (same rule as
     * {@link #phoneAvailable}); false otherwise. The unique index on the phone settles concurrent binds.
     */
    boolean bindPhone(Account account, Instant now, Instant releasedAfter);

    /** Stores an account whose phone was removed (phone and level). */
    void clearPhone(Account account, Instant now);

    /** Remembers that the account let go of the phone; starts its quarantine for other accounts. */
    void recordPhoneRelease(UUID accountId, PhoneNumber phone, Instant now);
}
