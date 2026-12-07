package io.votee.campaign.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import io.votee.campaign.application.port.CampaignEventPublisher;
import io.votee.campaign.application.port.Clock;
import io.votee.campaign.application.port.RuleSetHistory;
import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.event.CampaignEvent;
import io.votee.campaign.domain.event.CampaignTransitioned;
import io.votee.campaign.domain.event.RuleSetReplaced;
import io.votee.campaign.domain.exception.CampaignNotFoundException;
import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.model.Rules;
import io.votee.campaign.domain.repository.CampaignRepository;

/**
 * Write-side use cases. Each command is one transaction that loads the aggregate, applies the
 * domain method, saves it and turns the recorded domain events into the audit trail, rule-set
 * history and outbox events, so Voting Core sees every committed change exactly as committed.
 */
public class CampaignCommandService {
    private static final Logger log = LoggerFactory.getLogger(CampaignCommandService.class);
    static final int DUE_BATCH_SIZE = 50;
    static final String SCHEDULER_ACTOR = "scheduler";
    static final String VOTING_CORE_ACTOR = "voting-core";

    private final CampaignRepository campaigns;
    private final Clock clock;
    private final TransitionLog transitions;
    private final RuleSetHistory ruleSets;
    private final CampaignEventPublisher publisher;
    private final Duration finalizationGrace;

    public CampaignCommandService(CampaignRepository campaigns, Clock clock, TransitionLog transitions,
                                  RuleSetHistory ruleSets, CampaignEventPublisher publisher, Duration finalizationGrace) {
        this.campaigns = campaigns;
        this.clock = clock;
        this.transitions = transitions;
        this.ruleSets = ruleSets;
        this.publisher = publisher;
        this.finalizationGrace = finalizationGrace;
    }

    public record CreateCampaign(String name, Instant startsAt, Instant endsAt, String timezone, Rules rules,
                                 List<String> candidates) {}

    @Transactional
    public Campaign create(CreateCampaign cmd, String actor) {
        Instant now = clock.now();
        Campaign c = Campaign.draft(cmd.name(), cmd.startsAt(), cmd.endsAt(), cmd.timezone(), cmd.rules(),
                cmd.candidates() == null ? List.of() : cmd.candidates(), now);
        campaigns.save(c);
        dispatch(c, c.pullEvents(), actor, now);
        return c;
    }

    @Transactional
    public Campaign schedule(UUID id, String actor) {
        return execute(id, actor, Campaign::schedule);
    }

    @Transactional
    public Campaign pause(UUID id, String actor) {
        return execute(id, actor, Campaign::pause);
    }

    @Transactional
    public Campaign resume(UUID id, String actor) {
        return execute(id, actor, Campaign::resume);
    }

    @Transactional
    public Campaign end(UUID id, String reason, String actor) {
        return execute(id, actor, (c, now) -> c.endEarly(now, reason));
    }

    @Transactional
    public Campaign cancel(UUID id, String reason, String actor) {
        return execute(id, actor, (c, now) -> c.cancel(now, reason));
    }

    @Transactional
    public Campaign reschedule(UUID id, Instant startsAt, Instant endsAt, String actor) {
        return execute(id, actor, (c, now) -> c.reschedule(startsAt, endsAt, now));
    }

    @Transactional
    public Campaign replaceRules(UUID id, Rules rules, String actor) {
        return execute(id, actor, (c, now) -> c.replaceRules(rules, now));
    }

    @Transactional
    public Campaign addCandidate(UUID id, String name, String actor) {
        return execute(id, actor, (c, now) -> c.addCandidate(name, now));
    }

    @Transactional
    public Campaign withdrawCandidate(UUID id, UUID candidateId, String actor) {
        return execute(id, actor, (c, now) -> c.withdrawCandidate(candidateId, now));
    }

    /** Records a final tally published by Voting Core. Idempotent by tally version. */
    @Transactional
    public void recordFinalTally(UUID campaignId, int tallyVersion, String checksum) {
        if (apply(campaignId, VOTING_CORE_ACTOR, (c, now) -> c.recordFinalTally(tallyVersion, checksum, now)).changed()) {
            log.info("final tally recorded campaign={} version={} checksum={}", campaignId, tallyVersion, checksum);
        }
    }

    /** Records Voting Core's integrity review clearance. Idempotent by tally version. */
    @Transactional
    public void recordReviewClearance(UUID campaignId, int tallyVersion) {
        if (apply(campaignId, VOTING_CORE_ACTOR, (c, now) -> c.recordReviewClearance(tallyVersion, now)).changed()) {
            log.info("review clearance recorded campaign={} version={}", campaignId, tallyVersion);
        }
    }

    /**
     * Applies time-driven transitions to due campaigns. Rows are locked with SKIP LOCKED, so
     * several instances can run the scheduler without double-processing a campaign.
     */
    @Transactional
    public int advanceDueCampaigns() {
        List<UUID> due = campaigns.lockDueCampaignIds(finalizationGrace, DUE_BATCH_SIZE);
        for (UUID id : due) {
            apply(id, SCHEDULER_ACTOR, (c, now) -> c.advance(now, finalizationGrace));
        }
        return due.size();
    }

    private Campaign execute(UUID id, String actor, BiConsumer<Campaign, Instant> command) {
        return apply(id, actor, command).campaign();
    }

    private record Applied(Campaign campaign, boolean changed) {}

    private Applied apply(UUID id, String actor, BiConsumer<Campaign, Instant> command) {
        Instant now = clock.now();
        Campaign c = campaigns.findById(id).orElseThrow(() -> new CampaignNotFoundException(id));
        command.accept(c, now);
        List<CampaignEvent> events = c.pullEvents();
        if (events.isEmpty()) {
            return new Applied(c, false); // no-op command: nothing to save, audit or publish
        }
        campaigns.save(c); // optimistic lock check happens here
        dispatch(c, events, actor, now);
        return new Applied(c, true);
    }

    private void dispatch(Campaign c, List<CampaignEvent> events, String actor, Instant now) {
        boolean finalizing = false;
        for (CampaignEvent e : events) {
            switch (e) {
                case CampaignTransitioned t -> {
                    transitions.record(c.id(), t.from(), t.to(), t.reason(), actor, now);
                    finalizing |= t.entersFinalizing();
                }
                case RuleSetReplaced r -> ruleSets.record(c.id(), r.ruleSetVersion(), r.rules(), now);
                default -> {
                    // window and candidate changes are carried by the snapshot below
                }
            }
        }
        publisher.snapshotChanged(c, now);
        if (finalizing) {
            publisher.finalizationRequested(c, now);
        }
    }
}
