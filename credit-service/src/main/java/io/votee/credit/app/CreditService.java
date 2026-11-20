package io.votee.credit.app;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.votee.platform.Uuid7;
import io.votee.platform.web.ApiException;

/**
 * Credit operations. Balances only change through atomic conditional UPDATEs, and every change
 * appends a ledger entry whose (entry_type, reference) is unique, so retries and duplicate
 * events can never apply an operation twice. Invariant (checked by tests and reconciliation):
 * available = Σ available_delta and reserved = Σ reserved_delta per account.
 */
@Service
public class CreditService {
    private static final Logger log = LoggerFactory.getLogger(CreditService.class);
    static final long MIN_TTL_SECONDS = 30;
    static final long MAX_TTL_SECONDS = 3600;

    private final JdbcClient jdbc;

    CreditService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Account(String accountId, long available, long reserved) {}

    public record Reservation(UUID reservationId, UUID reservationKey, String accountId, long amount, String state,
                              Instant expiresAt, boolean created) {}

    public record LedgerEntry(long entryId, String entryType, long availableDelta, long reservedDelta, String reference,
                              Instant createdAt) {}

    /** Records a confirmed payment. Idempotent by payment reference. */
    @Transactional
    public Account grant(String accountId, long amount, String paymentReference) {
        requireAccountId(accountId);
        if (amount <= 0) throw ApiException.invalid("amount must be positive");
        if (paymentReference == null || paymentReference.isBlank()) throw ApiException.invalid("payment_reference is required");
        Instant now = now();
        jdbc.sql("""
                INSERT INTO credit_account (account_id, available, reserved, created_at, updated_at)
                VALUES (:a, 0, 0, :now, :now) ON CONFLICT (account_id) DO NOTHING
                """).param("a", accountId).param("now", ts(now)).update();

        String reference = "payment:" + paymentReference;
        Optional<Long> entry = jdbc.sql("""
                INSERT INTO credit_ledger_entry (account_id, entry_type, available_delta, reserved_delta, reference, created_at)
                VALUES (:a, 'GRANT', :amount, 0, :ref, :now)
                ON CONFLICT (entry_type, reference) DO NOTHING
                RETURNING entry_id
                """).param("a", accountId).param("amount", amount).param("ref", reference).param("now", ts(now))
                .query(Long.class).optional();
        if (entry.isEmpty()) {
            var previous = jdbc.sql("SELECT account_id, available_delta FROM credit_ledger_entry WHERE entry_type = 'GRANT' AND reference = :ref")
                    .param("ref", reference).query((rs, i) -> new Object[]{rs.getString(1), rs.getLong(2)}).single();
            if (!accountId.equals(previous[0]) || amount != (long) previous[1]) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PAYMENT_REFERENCE_REUSED",
                        "payment_reference was already used for a different grant");
            }
            return account(accountId).orElseThrow();
        }
        jdbc.sql("UPDATE credit_account SET available = available + :amount, updated_at = :now WHERE account_id = :a")
                .param("amount", amount).param("now", ts(now)).param("a", accountId).update();
        return account(accountId).orElseThrow();
    }

    @Transactional(readOnly = true)
    public Optional<Account> account(String accountId) {
        return jdbc.sql("SELECT account_id, available, reserved FROM credit_account WHERE account_id = :a")
                .param("a", accountId)
                .query((rs, i) -> new Account(rs.getString(1), rs.getLong(2), rs.getLong(3))).optional();
    }

    @Transactional(readOnly = true)
    public List<LedgerEntry> ledger(String accountId) {
        return jdbc.sql("""
                SELECT entry_id, entry_type, available_delta, reserved_delta, reference, created_at
                  FROM credit_ledger_entry WHERE account_id = :a ORDER BY entry_id
                """).param("a", accountId)
                .query((rs, i) -> new LedgerEntry(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                        rs.getString(5), rs.getTimestamp(6).toInstant())).list();
    }

    /**
     * Reserves credit for a paid vote attempt. Idempotent by reservation key: a retry returns
     * the existing reservation. The reservation row is inserted first, so concurrent requests
     * with the same key wait on its unique index; the balance is then decremented with a
     * conditional UPDATE (never below zero). Insufficient credit rolls back the whole transaction.
     */
    @Transactional
    public Reservation reserve(UUID key, String accountId, long amount, long ttlSeconds) {
        requireAccountId(accountId);
        if (key == null) throw ApiException.invalid("reservation_key is required");
        if (amount <= 0) throw ApiException.invalid("amount must be positive");
        long ttl = Math.clamp(ttlSeconds <= 0 ? 600 : ttlSeconds, MIN_TTL_SECONDS, MAX_TTL_SECONDS);
        Instant now = now();
        UUID id = Uuid7.next();
        Instant expiresAt = now.plusSeconds(ttl);

        int inserted = jdbc.sql("""
                INSERT INTO credit_reservation
                    (reservation_id, reservation_key, account_id, amount, state, expires_at, next_check_at, created_at, updated_at)
                VALUES (:id, :key, :a, :amount, 'RESERVED', :exp, :exp, :now, :now)
                ON CONFLICT (reservation_key) DO NOTHING
                """).param("id", id).param("key", key).param("a", accountId).param("amount", amount)
                .param("exp", ts(expiresAt)).param("now", ts(now)).update();
        if (inserted == 0) {
            Reservation existing = byKey(key).orElseThrow();
            if (!existing.accountId().equals(accountId) || existing.amount() != amount) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "RESERVATION_KEY_REUSED",
                        "reservation_key was already used with a different account or amount");
            }
            return existing;
        }

        int debited = jdbc.sql("""
                UPDATE credit_account
                   SET available = available - :amount, reserved = reserved + :amount, updated_at = :now
                 WHERE account_id = :a AND available >= :amount
                """).param("amount", amount).param("now", ts(now)).param("a", accountId).update();
        if (debited == 0) {
            throw ApiException.conflict("INSUFFICIENT_CREDIT", "the credit balance is insufficient");
        }
        ledger(accountId, "RESERVE", -amount, amount, id.toString(), now);
        return new Reservation(id, key, accountId, amount, "RESERVED", expiresAt, true);
    }

    /** Captures a reservation once its vote is accepted. Idempotent. */
    @Transactional
    public Outcome capture(UUID reservationId, String reason) {
        return settle("reservation_id", reservationId, "CAPTURED", reason);
    }

    /** Releases a reservation whose vote can never be accepted. Idempotent. */
    @Transactional
    public Outcome releaseByKey(UUID reservationKey, String reason) {
        return settle("reservation_key", reservationKey, "RELEASED", reason);
    }

    @Transactional
    public Outcome release(UUID reservationId, String reason) {
        return settle("reservation_id", reservationId, "RELEASED", reason);
    }

    public enum Outcome { APPLIED, ALREADY_APPLIED, CONFLICT, NOT_FOUND }

    private Outcome settle(String column, UUID value, String target, String reason) {
        Instant now = now();
        var row = jdbc.sql("""
                UPDATE credit_reservation SET state = :target, resolution = :reason, updated_at = :now
                 WHERE %s = :v AND state = 'RESERVED'
                RETURNING reservation_id, account_id, amount
                """.formatted(column))
                .param("target", target).param("reason", reason).param("now", ts(now)).param("v", value)
                .query((rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)}).optional();
        if (row.isEmpty()) {
            Optional<String> state = jdbc.sql("SELECT state FROM credit_reservation WHERE " + column + " = :v")
                    .param("v", value).query(String.class).optional();
            if (state.isEmpty()) return Outcome.NOT_FOUND;
            if (state.get().equals(target)) return Outcome.ALREADY_APPLIED;
            // Capture after release (or vice versa) must never happen given Voting Core's
            // terminal attempt states; surface it loudly instead of corrupting balances.
            log.error("reservation {}={} is {} but {} was requested ({})", column, value, state.get(), target, reason);
            return Outcome.CONFLICT;
        }
        UUID id = (UUID) row.get()[0];
        String account = (String) row.get()[1];
        long amount = (long) row.get()[2];
        long availableDelta = target.equals("RELEASED") ? amount : 0;
        jdbc.sql("""
                UPDATE credit_account SET available = available + :avail, reserved = reserved - :amount, updated_at = :now
                 WHERE account_id = :a
                """).param("avail", availableDelta).param("amount", amount).param("now", ts(now)).param("a", account).update();
        ledger(account, target.equals("RELEASED") ? "RELEASE" : "CAPTURE", availableDelta, -amount, id.toString(), now);
        return Outcome.APPLIED;
    }

    /** Due reservations claimed for a resolution check; pushes next_check_at so other instances skip them. */
    @Transactional
    public List<Reservation> claimDue(int limit, java.time.Duration recheckDelay) {
        Instant now = now();
        return jdbc.sql("""
                UPDATE credit_reservation SET next_check_at = :next
                 WHERE reservation_id IN (
                       SELECT reservation_id FROM credit_reservation
                        WHERE state = 'RESERVED' AND next_check_at <= :now
                        ORDER BY next_check_at LIMIT :limit
                          FOR UPDATE SKIP LOCKED)
                RETURNING reservation_id, reservation_key, account_id, amount, state, expires_at
                """).param("next", ts(now.plus(recheckDelay))).param("now", ts(now)).param("limit", limit)
                .query((rs, i) -> new Reservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getLong(4), rs.getString(5), rs.getTimestamp(6).toInstant(), false)).list();
    }

    @Transactional(readOnly = true)
    public Optional<Reservation> byId(UUID id) {
        return find("reservation_id", id);
    }

    Optional<Reservation> byKey(UUID key) {
        return find("reservation_key", key);
    }

    private Optional<Reservation> find(String column, UUID value) {
        return jdbc.sql("SELECT reservation_id, reservation_key, account_id, amount, state, expires_at FROM credit_reservation WHERE "
                        + column + " = :v")
                .param("v", value)
                .query((rs, i) -> new Reservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getLong(4), rs.getString(5), rs.getTimestamp(6).toInstant(), false)).optional();
    }

    private void ledger(String account, String type, long availableDelta, long reservedDelta, String reference, Instant now) {
        jdbc.sql("""
                INSERT INTO credit_ledger_entry (account_id, entry_type, available_delta, reserved_delta, reference, created_at)
                VALUES (:a, :type, :avail, :res, :ref, :now)
                """).param("a", account).param("type", type).param("avail", availableDelta).param("res", reservedDelta)
                .param("ref", reference).param("now", ts(now)).update();
    }

    private Instant now() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    private static void requireAccountId(String accountId) {
        if (accountId == null || accountId.isBlank() || accountId.length() > 128)
            throw ApiException.invalid("account id must be 1-128 characters");
    }
}
