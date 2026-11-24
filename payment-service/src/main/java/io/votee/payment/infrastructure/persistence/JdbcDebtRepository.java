package io.votee.payment.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.DebtState;
import io.votee.payment.domain.repository.DebtRepository;

/** {@code payment_debt}. */
@Repository
class JdbcDebtRepository implements DebtRepository {
    private static final String COLUMNS = "debt_id, account_id, campaign_id, order_id, amount, currency, state, created_at";

    private final JdbcClient jdbc;

    JdbcDebtRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(Debt d, Instant now) {
        return jdbc.sql("""
                INSERT INTO payment_debt (debt_id, account_id, campaign_id, order_id, amount, currency, state, created_at, updated_at)
                VALUES (:id, :account, :campaign, :order, :amount, :currency, :state, :created, :now)
                ON CONFLICT (order_id) DO NOTHING
                """).param("id", d.id()).param("account", d.accountId()).param("campaign", d.campaignId())
                .param("order", d.orderId()).param("amount", d.amount()).param("currency", d.currency())
                .param("state", d.state().name()).param("created", Timestamp.from(d.createdAt())).param("now", Timestamp.from(now))
                .update() == 1;
    }

    @Override
    public Optional<Debt> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_debt WHERE debt_id = :id").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Debt> findOpen(String accountId, UUID campaignId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_debt WHERE account_id = :a AND campaign_id = :c AND state = 'OPEN' ORDER BY created_at LIMIT 1")
                .param("a", accountId).param("c", campaignId).query((rs, i) -> map(rs)).optional();
    }

    @Override
    public List<Debt> listByAccount(String accountId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_debt WHERE account_id = :a ORDER BY created_at, debt_id")
                .param("a", accountId).query((rs, i) -> map(rs)).list();
    }

    @Override
    public boolean settle(UUID debtId, UUID settlementOrderId, Instant now) {
        return jdbc.sql("""
                UPDATE payment_debt SET state = 'SETTLED', settled_by_order_id = :o, updated_at = :now
                 WHERE debt_id = :id AND state = 'OPEN'
                """).param("o", settlementOrderId).param("now", Timestamp.from(now)).param("id", debtId).update() == 1;
    }

    private static Debt map(ResultSet rs) throws SQLException {
        return new Debt(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                rs.getLong(5), rs.getString(6), DebtState.valueOf(rs.getString(7)), rs.getTimestamp(8).toInstant());
    }
}
