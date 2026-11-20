package io.votee.credit.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.CreditAmount;
import io.votee.credit.domain.repository.CreditAccountRepository;

/** {@code credit_account}. The CHECK constraints (≥ 0) back up the conditional updates. */
@Repository
class JdbcCreditAccountRepository implements CreditAccountRepository {
    private final JdbcClient jdbc;

    JdbcCreditAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CreditAccount> find(AccountId accountId) {
        return jdbc.sql("SELECT account_id, available, reserved FROM credit_account WHERE account_id = :a")
                .param("a", accountId.value())
                .query((rs, i) -> new CreditAccount(new AccountId(rs.getString(1)), rs.getLong(2), rs.getLong(3)))
                .optional();
    }

    @Override
    public void createIfAbsent(AccountId accountId, Instant now) {
        jdbc.sql("""
                INSERT INTO credit_account (account_id, available, reserved, created_at, updated_at)
                VALUES (:a, 0, 0, :now, :now) ON CONFLICT (account_id) DO NOTHING
                """).param("a", accountId.value()).param("now", Timestamp.from(now)).update();
    }

    @Override
    public void credit(AccountId accountId, CreditAmount amount, Instant now) {
        jdbc.sql("UPDATE credit_account SET available = available + :amount, updated_at = :now WHERE account_id = :a")
                .param("amount", amount.value()).param("now", Timestamp.from(now)).param("a", accountId.value()).update();
    }

    @Override
    public boolean tryMoveToReserved(AccountId accountId, CreditAmount amount, Instant now) {
        return jdbc.sql("""
                UPDATE credit_account
                   SET available = available - :amount, reserved = reserved + :amount, updated_at = :now
                 WHERE account_id = :a AND available >= :amount
                """).param("amount", amount.value()).param("now", Timestamp.from(now)).param("a", accountId.value())
                .update() == 1;
    }

    @Override
    public void applyDeltas(AccountId accountId, long availableDelta, long reservedDelta, Instant now) {
        jdbc.sql("""
                UPDATE credit_account SET available = available + :avail, reserved = reserved + :res, updated_at = :now
                 WHERE account_id = :a
                """).param("avail", availableDelta).param("res", reservedDelta).param("now", Timestamp.from(now))
                .param("a", accountId.value()).update();
    }
}
