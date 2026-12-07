package io.votee.campaign.infrastructure.persistence;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.repository.CampaignRepository;

/**
 * JPA adapter for {@link CampaignRepository}. {@code save} copies the aggregate's state onto
 * the entity managed by the current transaction (the one {@code findById} loaded), so
 * Hibernate's {@code @Version} check runs against the version that was read. {@code @Repository}
 * translates Hibernate's stale-state error into {@link OptimisticLockingFailureException}.
 */
@Repository
class JpaCampaignRepository implements CampaignRepository {
    private final EntityManager em;
    private final JdbcClient jdbc;

    JpaCampaignRepository(EntityManager em, JdbcClient jdbc) {
        this.em = em;
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Campaign> findById(UUID campaignId) {
        return Optional.ofNullable(em.find(CampaignJpaEntity.class, campaignId)).map(CampaignMapper::toDomain);
    }

    @Override
    public void save(Campaign campaign) {
        CampaignJpaEntity e = em.find(CampaignJpaEntity.class, campaign.id());
        if (e == null) {
            em.persist(CampaignMapper.newEntity(campaign));
        } else {
            if (e.version != campaign.version()) {
                throw new OptimisticLockingFailureException("campaign " + campaign.id() + " was modified concurrently");
            }
            CampaignMapper.copyState(campaign, e);
        }
        em.flush();
    }

    @Override
    public List<UUID> lockDueCampaignIds(Duration finalizationGrace, int limit) {
        return jdbc.sql("""
                SELECT campaign_id FROM campaign
                 WHERE (status = 'SCHEDULED' AND starts_at <= now())
                    OR (status IN ('SCHEDULED', 'ACTIVE', 'PAUSED') AND ends_at <= now())
                    OR (status = 'ENDED' AND ends_at + make_interval(secs => :grace) <= now())
                    OR (status = 'FINALIZED' AND review_period_seconds > 0
                        AND finalized_at + make_interval(secs => review_period_seconds) <= now()
                        AND review_cleared_tally_version = final_tally_version)
                 ORDER BY campaign_id
                 LIMIT :limit
                   FOR UPDATE SKIP LOCKED
                """)
                .param("grace", (double) finalizationGrace.toMillis() / 1000.0)
                .param("limit", limit)
                .query(UUID.class).list();
    }
}
