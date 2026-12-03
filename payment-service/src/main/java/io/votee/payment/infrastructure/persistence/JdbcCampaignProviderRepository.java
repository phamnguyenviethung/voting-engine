package io.votee.payment.infrastructure.persistence;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.payment.domain.model.CampaignProviderSetting;
import io.votee.payment.domain.repository.CampaignProviderRepository;

/** {@code campaign_payment_provider}: one row per (campaign, provider) that overrides the deployment's default. */
@Repository
class JdbcCampaignProviderRepository implements CampaignProviderRepository {
    private final JdbcClient jdbc;

    JdbcCampaignProviderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<CampaignProviderSetting> findByCampaign(UUID campaignId) {
        return jdbc.sql("SELECT campaign_id, provider, enabled, updated_by, updated_at FROM campaign_payment_provider WHERE campaign_id = :c ORDER BY provider")
                .param("c", campaignId)
                .query((rs, i) -> new CampaignProviderSetting(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3),
                        rs.getString(4), rs.getTimestamp(5).toInstant()))
                .list();
    }

    @Override
    public void upsert(CampaignProviderSetting s) {
        jdbc.sql("""
                INSERT INTO campaign_payment_provider (campaign_id, provider, enabled, updated_by, updated_at)
                VALUES (:c, :p, :enabled, :by, :at)
                ON CONFLICT (campaign_id, provider) DO UPDATE
                SET enabled = EXCLUDED.enabled, updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at
                """).param("c", s.campaignId()).param("p", s.provider()).param("enabled", s.enabled())
                .param("by", s.updatedBy()).param("at", Timestamp.from(s.updatedAt())).update();
    }

    @Override
    public boolean delete(UUID campaignId, String provider) {
        return jdbc.sql("DELETE FROM campaign_payment_provider WHERE campaign_id = :c AND provider = :p")
                .param("c", campaignId).param("p", provider).update() == 1;
    }
}
