package io.votee.campaign.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.campaign.domain.model.VotePackage;
import io.votee.campaign.domain.repository.VotePackageRepository;

/** {@code vote_package}. */
@Repository
class JdbcVotePackageRepository implements VotePackageRepository {
    private static final String COLUMNS = "package_id, campaign_id, name, price, currency, credits, active";

    private final JdbcClient jdbc;

    JdbcVotePackageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(VotePackage p, Instant now) {
        jdbc.sql("""
                INSERT INTO vote_package (package_id, campaign_id, name, price, currency, credits, active, created_at, updated_at)
                VALUES (:id, :campaign, :name, :price, :currency, :credits, :active, :now, :now)
                """).param("id", p.packageId()).param("campaign", p.campaignId()).param("name", p.name())
                .param("price", p.price()).param("currency", p.currency()).param("credits", p.credits())
                .param("active", p.active()).param("now", Timestamp.from(now)).update();
    }

    @Override
    public void update(VotePackage p, Instant now) {
        jdbc.sql("""
                UPDATE vote_package SET name = :name, price = :price, currency = :currency, credits = :credits,
                       active = :active, updated_at = :now
                 WHERE package_id = :id AND campaign_id = :campaign
                """).param("id", p.packageId()).param("campaign", p.campaignId()).param("name", p.name())
                .param("price", p.price()).param("currency", p.currency()).param("credits", p.credits())
                .param("active", p.active()).param("now", Timestamp.from(now)).update();
    }

    @Override
    public Optional<VotePackage> find(UUID campaignId, UUID packageId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM vote_package WHERE campaign_id = :c AND package_id = :p")
                .param("c", campaignId).param("p", packageId).query((rs, i) -> map(rs)).optional();
    }

    @Override
    public List<VotePackage> list(UUID campaignId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM vote_package WHERE campaign_id = :c ORDER BY created_at, package_id")
                .param("c", campaignId).query((rs, i) -> map(rs)).list();
    }

    private static VotePackage map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new VotePackage(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getLong(4),
                rs.getString(5), rs.getLong(6), rs.getBoolean(7));
    }
}
