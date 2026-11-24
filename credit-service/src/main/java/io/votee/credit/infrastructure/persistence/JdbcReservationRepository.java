package io.votee.credit.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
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
import io.votee.credit.domain.model.CreditAmount;
import io.votee.credit.domain.model.Reservation;
import io.votee.credit.domain.model.ReservationRef;
import io.votee.credit.domain.model.ReservationState;
import io.votee.credit.domain.repository.ReservationRepository;

/** {@code credit_reservation}. */
@Repository
class JdbcReservationRepository implements ReservationRepository {
    private static final String COLUMNS = "reservation_id, reservation_key, account_id, campaign_id, amount, state, expires_at";

    private final JdbcClient jdbc;

    JdbcReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(Reservation r, Instant now) {
        return jdbc.sql("""
                INSERT INTO credit_reservation
                    (reservation_id, reservation_key, account_id, campaign_id, amount, state, expires_at, next_check_at, created_at, updated_at)
                VALUES (:id, :key, :a, :c, :amount, :state, :exp, :exp, :now, :now)
                ON CONFLICT (reservation_key) DO NOTHING
                """).param("id", r.reservationId()).param("key", r.reservationKey()).param("a", r.accountId().value()).param("c", r.campaignId().value())
                .param("amount", r.amount().value()).param("state", r.state().name())
                .param("exp", Timestamp.from(r.expiresAt())).param("now", Timestamp.from(now))
                .update() == 1;
    }

    @Override
    public Optional<Reservation> find(ReservationRef ref) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM credit_reservation WHERE " + column(ref) + " = :v")
                .param("v", ref.value()).query((rs, i) -> map(rs)).optional();
    }

    @Override
    public Optional<Reservation> transitionFromReserved(ReservationRef ref, ReservationState target, String reason, Instant now) {
        return jdbc.sql("""
                UPDATE credit_reservation SET state = :target, resolution = :reason, updated_at = :now
                 WHERE %s = :v AND state = 'RESERVED'
                RETURNING %s
                """.formatted(column(ref), COLUMNS))
                .param("target", target.name()).param("reason", reason).param("now", Timestamp.from(now))
                .param("v", ref.value())
                .query((rs, i) -> map(rs)).optional();
    }

    @Override
    public List<Reservation> claimDue(int limit, Instant now, Instant nextCheckAt) {
        return jdbc.sql("""
                UPDATE credit_reservation SET next_check_at = :next
                 WHERE reservation_id IN (
                       SELECT reservation_id FROM credit_reservation
                        WHERE state = 'RESERVED' AND next_check_at <= :now
                        ORDER BY next_check_at LIMIT :limit
                          FOR UPDATE SKIP LOCKED)
                RETURNING %s
                """.formatted(COLUMNS))
                .param("next", Timestamp.from(nextCheckAt)).param("now", Timestamp.from(now)).param("limit", limit)
                .query((rs, i) -> map(rs)).list();
    }

    private static String column(ReservationRef ref) {
        return switch (ref) {
            case ReservationRef.ById ignored -> "reservation_id";
            case ReservationRef.ByKey ignored -> "reservation_key";
        };
    }

    private static Reservation map(ResultSet rs) throws SQLException {
        return new Reservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                new BalanceKey(new AccountId(rs.getString(3)), new CampaignId(rs.getObject(4, UUID.class))),
                new CreditAmount(rs.getLong(5)), ReservationState.valueOf(rs.getString(6)), rs.getTimestamp(7).toInstant());
    }
}
