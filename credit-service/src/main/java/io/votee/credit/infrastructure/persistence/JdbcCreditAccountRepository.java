package io.votee.credit.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.CampaignId;
import io.votee.credit.domain.model.CreditAccount;
import io.votee.credit.domain.model.CreditAmount;
import io.votee.credit.domain.repository.CreditAccountRepository;

/** {@code credit_account}, one row per (account, campaign). The CHECK constraints (>= 0) back up the conditional updates. */
@Repository
class JdbcCreditAccountRepository implements CreditAccountRepository {
    private final JdbcClient jdbc;

    JdbcCreditAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<CreditAccount> find(BalanceKey key) {
        return jdbc.sql("""
                SELECT account_id, campaign_id, available, reserved FROM credit_account
                 WHERE account_id = :a AND campaign_id = :c
                """).param("a", key.accountId().value()).param("c", key.campaignId().value())
                .query((rs, i) -> new CreditAccount(
                        new BalanceKey(new AccountId(rs.getString(1)), new CampaignId(rs.getObject(2, java.util.UUID.class))),
                        rs.getLong(3), rs.getLong(4)))
                .optional();
    }

    @Override
    public void createIfAbsent(BalanceKey key, Instant now) {
        jdbc.sql("""
                INSERT INTO credit_account (account_id, campaign_id, available, reserved, created_at, updated_at)
                VALUES (:a, :c, 0, 0, :now, :now) ON CONFLICT (account_id, campaign_id) DO NOTHING
                """).param("a", key.accountId().value()).param("c", key.campaignId().value())
                .param("now", Timestamp.from(now)).update();
    }

    @Override
    public void credit(BalanceKey key, CreditAmount amount, Instant now) {
        jdbc.sql("""
                UPDATE credit_account SET available = available + :amount, updated_at = :now
                 WHERE account_id = :a AND campaign_id = :c
                """).param("amount", amount.value()).param("now", Timestamp.from(now))
                .param("a", key.accountId().value()).param("c", key.campaignId().value()).update();
    }

    @Override
    public boolean tryMoveToReserved(BalanceKey key, CreditAmount amount, Instant now) {
        return jdbc.sql("""
                UPDATE credit_account
                   SET available = available - :amount, reserved = reserved + :amount, updated_at = :now
                 WHERE account_id = :a AND campaign_id = :c AND available >= :amount
                """).param("amount", amount.value()).param("now", Timestamp.from(now))
                .param("a", key.accountId().value()).param("c", key.campaignId().value())
                .update() == 1;
    }

    @Override
    public void applyDeltas(BalanceKey key, long availableDelta, long reservedDelta, Instant now) {
        jdbc.sql("""
                UPDATE credit_account SET available = available + :avail, reserved = reserved + :res, updated_at = :now
                 WHERE account_id = :a AND campaign_id = :c
                """).param("avail", availableDelta).param("res", reservedDelta).param("now", Timestamp.from(now))
                .param("a", key.accountId().value()).param("c", key.campaignId().value()).update();
    }

    @Override
    public boolean lock(BalanceKey key) {
        return jdbc.sql("SELECT 1 FROM credit_account WHERE account_id = :a AND campaign_id = :c FOR UPDATE")
                .param("a", key.accountId().value()).param("c", key.campaignId().value())
                .query(Integer.class).optional().isPresent();
    }

    @Override
    public long debitUpTo(BalanceKey key, long max, Instant now) {
        // The CTE locks the row and reads the balance the update then subtracts from, so the
        // amount taken and the new balance come from the same row version.
        return jdbc.sql("""
                WITH cur AS (
                    SELECT account_id, campaign_id, LEAST(:max, available) AS taken
                      FROM credit_account WHERE account_id = :a AND campaign_id = :c FOR UPDATE)
                UPDATE credit_account t SET available = t.available - cur.taken, updated_at = :now
                  FROM cur WHERE t.account_id = cur.account_id AND t.campaign_id = cur.campaign_id
                RETURNING cur.taken
                """).param("max", max).param("now", Timestamp.from(now))
                .param("a", key.accountId().value()).param("c", key.campaignId().value())
                .query(Long.class).optional().orElse(0L);
    }
}
