package io.votee.payment.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.payment.domain.model.CheckoutInstruction;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderKind;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.repository.OrderRepository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** {@code payment_order}. */
@Repository
class JdbcOrderRepository implements OrderRepository {
    private static final String COLUMNS = "order_id, account_id, campaign_id, package_id, kind, amount, currency, credits, "
            + "state, debt_id, checkout_url, refunded_credits, created_at, checkout_method, checkout_fields, provider, method";
    private static final TypeReference<Map<String, String>> FIELDS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    JdbcOrderRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public boolean insertIfNonePending(Order o, Instant now) {
        CheckoutInstruction checkout = o.checkout();
        return jdbc.sql("""
                INSERT INTO payment_order (order_id, account_id, campaign_id, package_id, kind, provider, method, amount, currency,
                                           credits, state, debt_id, checkout_url, checkout_method, checkout_fields, pending_key,
                                           created_at, updated_at)
                VALUES (:id, :account, :campaign, :package, :kind, :provider, :method, :amount, :currency, :credits, 'PENDING',
                        :debt, :url, :checkoutMethod, CAST(:fields AS json), :key, :created, :now)
                ON CONFLICT (pending_key) WHERE state = 'PENDING' DO NOTHING
                """).param("id", o.id()).param("account", o.accountId()).param("campaign", o.campaignId())
                .param("package", o.packageId()).param("kind", o.kind().name()).param("provider", o.provider())
                .param("method", o.method()).param("amount", o.amount())
                .param("currency", o.currency()).param("credits", o.credits()).param("debt", o.debtId())
                .param("url", checkout.url()).param("checkoutMethod", checkout.method())
                .param("fields", mapper.writeValueAsString(checkout.fields())).param("key", o.pendingKey())
                .param("created", Timestamp.from(o.createdAt())).param("now", Timestamp.from(now)).update() == 1;
    }

    @Override
    public Optional<Order> findPending(String pendingKey) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_order WHERE pending_key = :key AND state = 'PENDING'").param("key", pendingKey)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Order> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_order WHERE order_id = :id").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public List<Order> listByAccount(String accountId, UUID campaignId, After after, int limit) {
        var sql = new StringBuilder("SELECT " + COLUMNS + " FROM payment_order WHERE account_id = :account");
        var params = new HashMap<String, Object>(Map.of("account", accountId, "n", limit));
        if (campaignId != null) {
            sql.append(" AND campaign_id = :campaign");
            params.put("campaign", campaignId);
        }
        if (after != null) {
            sql.append(" AND (created_at, order_id) < (:created, :order)");
            params.put("created", Timestamp.from(after.createdAt()));
            params.put("order", after.orderId());
        }
        return jdbc.sql(sql.append(" ORDER BY created_at DESC, order_id DESC LIMIT :n").toString()).params(params)
                .query((rs, i) -> map(rs)).list();
    }

    @Override
    public Optional<Order> findForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_order WHERE order_id = :id FOR UPDATE").param("id", id)
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Order> findPendingSettlement(UUID debtId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM payment_order WHERE debt_id = :d AND state = 'PENDING' ORDER BY created_at LIMIT 1")
                .param("d", debtId).query((rs, i) -> map(rs)).optional();
    }

    @Override
    public void updateState(UUID id, OrderState state, Instant now) {
        jdbc.sql("UPDATE payment_order SET state = :state, updated_at = :now WHERE order_id = :id")
                .param("state", state.name()).param("now", Timestamp.from(now)).param("id", id).update();
    }

    @Override
    public void markRefunded(UUID id, long refundedCredits, Instant now) {
        // A paid order becomes REFUNDED. An order that a dispute moved meanwhile keeps its state but records what was refunded.
        jdbc.sql("UPDATE payment_order SET state = CASE WHEN state = 'PAID' THEN 'REFUNDED' ELSE state END, refunded_credits = :r, updated_at = :now"
                + " WHERE order_id = :id AND state IN ('PAID', 'DISPUTED')")
                .param("r", refundedCredits).param("now", Timestamp.from(now)).param("id", id).update();
    }

    @Override
    public List<Order> claimPendingForReconciliation(Instant olderThan, Collection<String> providers, int limit, Instant now) {
        return jdbc.sql("""
                UPDATE payment_order SET reconciled_at = :now
                 WHERE order_id IN (
                       SELECT order_id FROM payment_order
                        WHERE state = 'PENDING' AND provider IN (:providers) AND created_at < :t
                        ORDER BY COALESCE(reconciled_at, created_at) LIMIT :n
                          FOR UPDATE SKIP LOCKED)
                RETURNING %s
                """.formatted(COLUMNS))
                .param("now", Timestamp.from(now)).param("providers", providers).param("t", Timestamp.from(olderThan)).param("n", limit)
                .query((rs, i) -> map(rs)).list();
    }

    private Order map(ResultSet rs) throws SQLException {
        String url = rs.getString(11);
        CheckoutInstruction checkout = url == null ? null
                : new CheckoutInstruction(url, rs.getString(14), mapper.readValue(rs.getString(15), FIELDS));
        return new Order(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                OrderKind.valueOf(rs.getString(5)), rs.getString(16), rs.getString(17), rs.getLong(6), rs.getString(7), rs.getLong(8),
                OrderState.valueOf(rs.getString(9)),
                rs.getObject(10, UUID.class), checkout, rs.getLong(12), rs.getTimestamp(13).toInstant());
    }
}
