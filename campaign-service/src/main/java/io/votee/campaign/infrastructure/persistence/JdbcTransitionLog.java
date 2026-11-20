package io.votee.campaign.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.model.CampaignStatus;

/** {@code campaign_transition}: append-only audit trail. */
@Repository
class JdbcTransitionLog implements TransitionLog {
    private final JdbcClient jdbc;

    JdbcTransitionLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(UUID campaignId, CampaignStatus from, CampaignStatus to, String reason, String actor, Instant at) {
        jdbc.sql("""
                INSERT INTO campaign_transition (campaign_id, from_status, to_status, reason, actor, occurred_at)
                VALUES (:id, :from, :to, :reason, :actor, :at)
                """)
                .param("id", campaignId)
                .param("from", from == null ? null : from.name())
                .param("to", to.name())
                .param("reason", reason)
                .param("actor", actor)
                .param("at", Timestamp.from(at))
                .update();
    }

    @Override
    public List<Entry> list(UUID campaignId) {
        return jdbc.sql("""
                SELECT from_status, to_status, reason, actor, occurred_at
                  FROM campaign_transition WHERE campaign_id = :id ORDER BY id
                """).param("id", campaignId)
                .query((rs, i) -> new Entry(
                        rs.getString(1) == null ? null : CampaignStatus.valueOf(rs.getString(1)),
                        CampaignStatus.valueOf(rs.getString(2)), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()))
                .list();
    }
}
