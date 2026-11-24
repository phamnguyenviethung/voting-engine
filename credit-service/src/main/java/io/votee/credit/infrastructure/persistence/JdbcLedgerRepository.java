package io.votee.credit.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.credit.domain.model.AccountId;
import io.votee.credit.domain.model.BalanceKey;
import io.votee.credit.domain.model.CampaignId;
import io.votee.credit.domain.model.LedgerEntry;
import io.votee.credit.domain.model.LedgerEntryType;
import io.votee.credit.domain.model.PostedLedgerEntry;
import io.votee.credit.domain.repository.LedgerRepository;

/** {@code credit_ledger_entry}: append-only (a trigger forbids UPDATE/DELETE). */
@Repository
class JdbcLedgerRepository implements LedgerRepository {
    private final JdbcClient jdbc;

    JdbcLedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean appendIfAbsent(LedgerEntry e, Instant now) {
        return jdbc.sql("""
                INSERT INTO credit_ledger_entry (account_id, campaign_id, entry_type, available_delta, reserved_delta, reference, created_at)
                VALUES (:a, :c, :type, :avail, :res, :ref, :now)
                ON CONFLICT (entry_type, reference) DO NOTHING
                """).param("a", e.accountId().value()).param("c", e.campaignId().value()).param("type", e.type().name())
                .param("avail", e.availableDelta()).param("res", e.reservedDelta())
                .param("ref", e.reference()).param("now", Timestamp.from(now))
                .update() == 1;
    }

    @Override
    public void append(LedgerEntry e, Instant now) {
        jdbc.sql("""
                INSERT INTO credit_ledger_entry (account_id, campaign_id, entry_type, available_delta, reserved_delta, reference, created_at)
                VALUES (:a, :c, :type, :avail, :res, :ref, :now)
                """).param("a", e.accountId().value()).param("c", e.campaignId().value()).param("type", e.type().name())
                .param("avail", e.availableDelta()).param("res", e.reservedDelta())
                .param("ref", e.reference()).param("now", Timestamp.from(now))
                .update();
    }

    @Override
    public Optional<LedgerEntry> find(LedgerEntryType type, String reference) {
        return jdbc.sql("""
                SELECT account_id, campaign_id, available_delta, reserved_delta FROM credit_ledger_entry
                 WHERE entry_type = :type AND reference = :ref
                """).param("type", type.name()).param("ref", reference)
                .query((rs, i) -> new LedgerEntry(
                        new BalanceKey(new AccountId(rs.getString(1)), new CampaignId(rs.getObject(2, UUID.class))),
                        type, rs.getLong(3), rs.getLong(4), reference))
                .optional();
    }

    @Override
    public List<PostedLedgerEntry> listByBalance(BalanceKey key) {
        return jdbc.sql("""
                SELECT entry_id, entry_type, available_delta, reserved_delta, reference, created_at
                  FROM credit_ledger_entry WHERE account_id = :a AND campaign_id = :c ORDER BY entry_id
                """).param("a", key.accountId().value()).param("c", key.campaignId().value())
                .query((rs, i) -> new PostedLedgerEntry(rs.getLong(1), LedgerEntryType.valueOf(rs.getString(2)),
                        rs.getLong(3), rs.getLong(4), rs.getString(5), rs.getTimestamp(6).toInstant()))
                .list();
    }
}
