package io.votee.campaign.app;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.votee.campaign.domain.Campaign;
import io.votee.campaign.domain.CampaignStatus;
import io.votee.campaign.domain.Rules;
import io.votee.campaign.domain.Transition;
import io.votee.platform.outbox.OutboxWriter;
import io.votee.platform.web.ApiException;
import tools.jackson.databind.ObjectMapper;

/**
 * Application service. Each command is one transaction that updates the aggregate, writes the
 * audit trail and appends the snapshot event to the outbox, so Voting Core sees every committed
 * change exactly as committed.
 */
@Service
public class CampaignService {
    private static final Logger log = LoggerFactory.getLogger(CampaignService.class);

    private final CampaignRepository campaigns;
    private final JdbcClient jdbc;
    private final DbClock clock;
    private final OutboxWriter outbox;
    private final ObjectMapper mapper;
    private final CampaignProperties props;

    CampaignService(CampaignRepository campaigns, JdbcClient jdbc, DbClock clock, OutboxWriter outbox,
                    ObjectMapper mapper, CampaignProperties props) {
        this.campaigns = campaigns;
        this.jdbc = jdbc;
        this.clock = clock;
        this.outbox = outbox;
        this.mapper = mapper;
        this.props = props;
    }

    public record CreateCampaign(String name, Instant startsAt, Instant endsAt, String timezone, Rules rules,
                                 List<String> candidates) {}

    @Transactional
    public Campaign create(CreateCampaign cmd, String actor) {
        Instant now = clock.now();
        Campaign c = Campaign.draft(cmd.name(), cmd.startsAt(), cmd.endsAt(), cmd.timezone(), cmd.rules(),
                cmd.candidates() == null ? List.of() : cmd.candidates(), now);
        campaigns.saveAndFlush(c);
        audit(c, new Transition(null, CampaignStatus.DRAFT, "created"), actor, now);
        recordRuleSet(c, now);
        publish(c, List.of(), now);
        return c;
    }

    @Transactional(readOnly = true)
    public Campaign get(UUID id) {
        Campaign c = load(id);
        c.candidates().size(); // initialize within the transaction
        return c;
    }

    /** Runs a lifecycle command; the function returns the transition it caused (or null). */
    @Transactional
    public Campaign command(UUID id, String actor, BiFunction<Campaign, Instant, Transition> fn) {
        Instant now = clock.now();
        Campaign c = load(id);
        int rulesBefore = c.ruleSetVersion();
        long snapshotBefore = c.snapshotVersion();
        Transition t = fn.apply(c, now);
        if (c.snapshotVersion() == snapshotBefore) {
            return c; // no-op
        }
        campaigns.saveAndFlush(c); // optimistic lock check happens here
        if (t != null) {
            audit(c, t, actor, now);
        }
        if (c.ruleSetVersion() != rulesBefore) {
            recordRuleSet(c, now);
        }
        publish(c, t == null ? List.of() : List.of(t), now);
        return c;
    }

    /**
     * Applies time-driven transitions to due campaigns. Rows are locked with SKIP LOCKED, so
     * several instances can run the scheduler without double-processing a campaign.
     */
    @Transactional
    public int advanceDueCampaigns() {
        Instant now = clock.now();
        List<UUID> due = jdbc.sql("""
                SELECT campaign_id FROM campaign
                 WHERE (status = 'SCHEDULED' AND starts_at <= now())
                    OR (status IN ('SCHEDULED', 'ACTIVE', 'PAUSED') AND ends_at <= now())
                    OR (status = 'ENDED' AND ends_at + make_interval(secs => :grace) <= now())
                 ORDER BY campaign_id
                 LIMIT 50
                   FOR UPDATE SKIP LOCKED
                """)
                .param("grace", (double) props.finalizationGrace().toMillis() / 1000.0)
                .query(UUID.class).list();
        for (UUID id : due) {
            Campaign c = load(id);
            List<Transition> ts = c.advance(now, props.finalizationGrace());
            if (ts.isEmpty()) continue;
            campaigns.saveAndFlush(c);
            for (Transition t : ts) {
                audit(c, t, "scheduler", now);
            }
            publish(c, ts, now);
        }
        return due.size();
    }

    @Transactional
    public void recordFinalTally(UUID campaignId, int tallyVersion, String checksum) {
        Instant now = clock.now();
        Campaign c = load(campaignId);
        c.recordFinalTally(tallyVersion, checksum, now).ifPresent(t -> {
            campaigns.saveAndFlush(c);
            audit(c, t, "voting-core", now);
            publish(c, List.of(t), now);
            log.info("final tally recorded campaign={} version={} checksum={}", campaignId, tallyVersion, checksum);
        });
    }

    @Transactional(readOnly = true)
    public List<TransitionView> transitions(UUID id) {
        load(id);
        return jdbc.sql("""
                SELECT from_status, to_status, reason, actor, occurred_at
                  FROM campaign_transition WHERE campaign_id = :id ORDER BY id
                """).param("id", id)
                .query((rs, i) -> new TransitionView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5).toInstant()))
                .list();
    }

    public record TransitionView(String fromStatus, String toStatus, String reason, String actor, Instant occurredAt) {}

    private Campaign load(UUID id) {
        return campaigns.findById(id).orElseThrow(() -> ApiException.notFound("campaign " + id));
    }

    private void publish(Campaign c, List<Transition> transitions, Instant now) {
        outbox.append(SnapshotPayloads.SNAPSHOT_PUBLISHED, "campaign", c.id().toString(), c.id().toString(),
                SnapshotPayloads.snapshot(c), now);
        if (transitions.stream().anyMatch(t -> t.to() == CampaignStatus.FINALIZING)) {
            outbox.append(SnapshotPayloads.FINALIZATION_REQUESTED, "campaign", c.id().toString(), c.id().toString(),
                    new SnapshotPayloads.FinalizationRequested(c.id(), c.endsAt(), c.snapshotVersion()), now);
        }
    }

    private void audit(Campaign c, Transition t, String actor, Instant now) {
        jdbc.sql("""
                INSERT INTO campaign_transition (campaign_id, from_status, to_status, reason, actor, occurred_at)
                VALUES (:id, :from, :to, :reason, :actor, :at)
                """)
                .param("id", c.id())
                .param("from", t.from() == null ? null : t.from().name())
                .param("to", t.to().name())
                .param("reason", t.reason())
                .param("actor", actor)
                .param("at", java.sql.Timestamp.from(now))
                .update();
    }

    private void recordRuleSet(Campaign c, Instant now) {
        jdbc.sql("""
                INSERT INTO rule_set_history (campaign_id, rule_set_version, rules, created_at)
                VALUES (:id, :version, CAST(:rules AS jsonb), :at)
                """)
                .param("id", c.id())
                .param("version", c.ruleSetVersion())
                .param("rules", mapper.writeValueAsString(c.rules()))
                .param("at", java.sql.Timestamp.from(now))
                .update();
    }
}
