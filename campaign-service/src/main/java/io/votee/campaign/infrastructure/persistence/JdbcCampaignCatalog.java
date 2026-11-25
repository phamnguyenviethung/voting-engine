package io.votee.campaign.infrastructure.persistence;

import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.campaign.application.port.CampaignCatalog;
import io.votee.campaign.domain.model.CampaignStatus;
import io.votee.campaign.domain.model.MinIdentity;

/**
 * Public listing as one keyset-paged query: newest start first, the page boundary is (starts_at, campaign_id).
 * The constant status predicate is the one of {@code campaign_public_idx} so the planner can use that index.
 */
@Repository
class JdbcCampaignCatalog implements CampaignCatalog {
    private static final String SELECT = """
            SELECT c.campaign_id, c.name, c.status, c.starts_at, c.ends_at, c.timezone, c.paid_vote_price, c.min_identity,
                   (SELECT count(*) FROM candidate k WHERE k.campaign_id = c.campaign_id AND k.status = 'ACTIVE') AS candidate_count
              FROM campaign c
             WHERE c.status NOT IN ('DRAFT', 'CANCELLED') AND c.status IN (:statuses)
            """;
    private static final String ORDER = " ORDER BY c.starts_at DESC, c.campaign_id DESC LIMIT :limit";

    private final JdbcClient jdbc;

    JdbcCampaignCatalog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Summary> list(Set<CampaignStatus> statuses, After after, int limit) {
        List<String> names = (statuses.isEmpty() ? Stream.of(CampaignStatus.values()).filter(CampaignStatus::publiclyVisible) : statuses.stream())
                .map(Enum::name).toList();
        var spec = after == null
                ? jdbc.sql(SELECT + ORDER)
                : jdbc.sql(SELECT + " AND (c.starts_at, c.campaign_id) < (:afterStart, :afterId)" + ORDER)
                        .param("afterStart", Timestamp.from(after.startsAt())).param("afterId", after.campaignId());
        return spec.param("statuses", names).param("limit", limit)
                .query((rs, n) -> new Summary(rs.getObject("campaign_id", UUID.class), rs.getString("name"),
                        CampaignStatus.valueOf(rs.getString("status")), rs.getTimestamp("starts_at").toInstant(),
                        rs.getTimestamp("ends_at").toInstant(), rs.getString("timezone"), rs.getInt("candidate_count"),
                        rs.getInt("paid_vote_price") > 0, MinIdentity.valueOf(rs.getString("min_identity"))))
                .list();
    }
}
