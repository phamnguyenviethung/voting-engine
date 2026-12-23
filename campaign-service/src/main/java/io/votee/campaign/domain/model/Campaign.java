package io.votee.campaign.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import io.votee.campaign.domain.event.CampaignEvent;
import io.votee.campaign.domain.event.CampaignTransitioned;
import io.votee.campaign.domain.event.CandidateAdded;
import io.votee.campaign.domain.event.CandidateWithdrawn;
import io.votee.campaign.domain.event.RuleSetReplaced;
import io.votee.campaign.domain.event.VotingWindowChanged;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.exception.LifecycleException;
import io.votee.platform.Uuid7;

/**
 * Campaign aggregate root. All lifecycle rules live here as plain methods taking the database
 * clock ({@code now}), so they are unit-testable without Spring or a database. Every change
 * that Voting Core must see increments {@code snapshotVersion} and records a domain event; the
 * application layer drains the events with {@link #pullEvents()} and turns them into the audit
 * trail, rule-set history and outbox messages. No events means nothing changed.
 *
 * <p>{@code version} is the optimistic-locking token of the persisted state. It is opaque to the
 * domain: the persistence adapter reads it on load and checks it on save.
 */
public class Campaign {

    private final UUID campaignId;
    private final String name;
    private CampaignStatus status;
    private Instant startsAt;
    private Instant endsAt;
    private final String timezone;
    private long snapshotVersion;
    private int ruleSetVersion;
    private Rules rules;
    private Integer finalTallyVersion;
    private String finalTallyChecksum;
    private Instant finalizedAt;
    private Integer reviewClearedTallyVersion;
    private final long version;
    private final Instant createdAt;
    private Instant updatedAt;
    private final List<Candidate> candidates;

    private final List<CampaignEvent> events = new ArrayList<>();

    private Campaign(UUID campaignId, String name, CampaignStatus status, Instant startsAt, Instant endsAt,
                     String timezone, long snapshotVersion, int ruleSetVersion, Rules rules,
                     Integer finalTallyVersion, String finalTallyChecksum, Instant finalizedAt,
                     Integer reviewClearedTallyVersion, long version,
                     Instant createdAt, Instant updatedAt, List<Candidate> candidates) {
        this.campaignId = campaignId;
        this.name = name;
        this.status = status;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.timezone = timezone;
        this.snapshotVersion = snapshotVersion;
        this.ruleSetVersion = ruleSetVersion;
        this.rules = rules;
        this.finalTallyVersion = finalTallyVersion;
        this.finalTallyChecksum = finalTallyChecksum;
        this.finalizedAt = finalizedAt;
        this.reviewClearedTallyVersion = reviewClearedTallyVersion;
        this.version = version;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.candidates = new ArrayList<>(candidates);
    }

    /** Creates a new campaign in DRAFT. Records the creation transition and rule set v1. */
    public static Campaign draft(String name, Instant startsAt, Instant endsAt, String timezone, Rules rules,
                                 List<String> candidateNames, Instant now) {
        requireWindow(startsAt, endsAt);
        if (!endsAt.isAfter(now)) throw new InvalidInputException("ends_at must be in the future");
        requireTimezone(timezone);
        requireRules(rules);
        var c = new Campaign(Uuid7.next(), requireName(name), CampaignStatus.DRAFT, startsAt, endsAt, timezone,
                1, 1, rules, null, null, null, null, 0, now, now, List.of());
        for (String n : candidateNames) {
            c.addCandidateUnchecked(n);
        }
        c.events.add(new CampaignTransitioned(c.campaignId, null, CampaignStatus.DRAFT, "created"));
        c.events.add(new RuleSetReplaced(c.campaignId, c.ruleSetVersion, rules));
        return c;
    }

    /** Rebuilds a persisted campaign. No validation and no events: the state was valid when stored. */
    public static Campaign rehydrate(UUID campaignId, String name, CampaignStatus status, Instant startsAt,
                                     Instant endsAt, String timezone, long snapshotVersion, int ruleSetVersion,
                                     Rules rules, Integer finalTallyVersion, String finalTallyChecksum,
                                     Instant finalizedAt, Integer reviewClearedTallyVersion, long version,
                                     Instant createdAt, Instant updatedAt, List<Candidate> candidates) {
        return new Campaign(campaignId, name, status, startsAt, endsAt, timezone, snapshotVersion, ruleSetVersion,
                rules, finalTallyVersion, finalTallyChecksum, finalizedAt, reviewClearedTallyVersion, version, createdAt,
                updatedAt, candidates);
    }

    // ---- lifecycle commands -------------------------------------------------------------

    public void schedule(Instant now) {
        expect(CampaignStatus.DRAFT, "schedule");
        if (activeCandidates() == 0) throw new LifecycleException("a campaign needs at least one active candidate");
        if (!endsAt.isAfter(now)) throw new LifecycleException("ends_at is in the past");
        move(CampaignStatus.SCHEDULED, "scheduled", now);
    }

    public void pause(Instant now) {
        expect(CampaignStatus.ACTIVE, "pause");
        move(CampaignStatus.PAUSED, "paused", now);
    }

    public void resume(Instant now) {
        expect(CampaignStatus.PAUSED, "resume");
        if (!now.isBefore(endsAt)) throw new LifecycleException("the voting window is over");
        move(CampaignStatus.ACTIVE, "resumed", now);
    }

    /** Ends voting before ends_at. The window is cut at {@code now}; this is audited. */
    public void endEarly(Instant now, String reason) {
        if (status != CampaignStatus.ACTIVE && status != CampaignStatus.PAUSED)
            throw new LifecycleException("cannot end a campaign in status " + status);
        if (now.isBefore(endsAt)) {
            endsAt = now.isAfter(startsAt) ? now : startsAt.plusMillis(1);
        }
        move(CampaignStatus.ENDED, "ended early: " + reason, now);
    }

    public void cancel(Instant now, String reason) {
        boolean beforeStart = status == CampaignStatus.SCHEDULED && now.isBefore(startsAt);
        if (status != CampaignStatus.DRAFT && !beforeStart)
            throw new LifecycleException("only draft campaigns or scheduled campaigns before their start can be cancelled");
        move(CampaignStatus.CANCELLED, "cancelled: " + reason, now);
    }

    /**
     * Applies time-driven transitions that are due at {@code now}: SCHEDULED → ACTIVE at
     * starts_at, ACTIVE/PAUSED/SCHEDULED → ENDED at ends_at, ENDED → FINALIZING once
     * {@code grace} has passed (grace must exceed Voting Core's transaction timeout), and
     * FINALIZED → CERTIFIED once the review period of the rules has passed since the first final tally and Voting
     * Core has cleared the current tally version. Without a clearance the result stays provisional.
     */
    public void advance(Instant now, Duration grace) {
        if (status == CampaignStatus.SCHEDULED && !now.isBefore(startsAt) && now.isBefore(endsAt)) {
            move(CampaignStatus.ACTIVE, "starts_at reached", now);
        }
        if ((status == CampaignStatus.SCHEDULED || status == CampaignStatus.ACTIVE || status == CampaignStatus.PAUSED)
                && !now.isBefore(endsAt)) {
            move(CampaignStatus.ENDED, "ends_at reached", now);
        }
        if (status == CampaignStatus.ENDED && !now.isBefore(endsAt.plus(grace))) {
            move(CampaignStatus.FINALIZING, "closing barrier passed", now);
        }
        if (status == CampaignStatus.FINALIZED && rules.reviewPeriodSeconds() > 0 && finalizedAt != null
                && !now.isBefore(finalizedAt.plusSeconds(rules.reviewPeriodSeconds()))
                && Objects.equals(reviewClearedTallyVersion, finalTallyVersion)) {
            move(CampaignStatus.CERTIFIED, "review period passed: result v" + finalTallyVersion + " is official", now);
        }
    }

    /**
     * Records a final tally from Voting Core. Idempotent: an older or equal version is ignored.
     * A newer version on a FINALIZED (or CERTIFIED) campaign is a correction, audited as a transition to the same status.
     */
    public void recordFinalTally(int tallyVersion, String checksum, Instant now) {
        if (status != CampaignStatus.FINALIZING && status != CampaignStatus.FINALIZED && status != CampaignStatus.CERTIFIED) {
            throw new LifecycleException("final tally received for campaign in status " + status);
        }
        if (finalTallyVersion != null && tallyVersion <= finalTallyVersion) {
            return;
        }
        finalTallyVersion = tallyVersion;
        finalTallyChecksum = checksum;
        if (status == CampaignStatus.FINALIZING) {
            finalizedAt = now;
            move(CampaignStatus.FINALIZED, "final tally v" + tallyVersion + " " + checksum, now);
            return;
        }
        touch(now);
        events.add(new CampaignTransitioned(campaignId, status, status,
                "final tally corrected to v" + tallyVersion + " " + checksum));
    }

    /**
     * Records that Voting Core's integrity review of a tally version is complete. Idempotent: an older or equal
     * version is ignored, and so is anything on a CERTIFIED campaign. A correction publishes a newer tally version,
     * which needs its own clearance.
     */
    public void recordReviewClearance(int tallyVersion, Instant now) {
        if (status == CampaignStatus.CERTIFIED) return;
        if (status != CampaignStatus.FINALIZED) {
            throw new LifecycleException("review clearance received for campaign in status " + status);
        }
        if (reviewClearedTallyVersion != null && tallyVersion <= reviewClearedTallyVersion) {
            return;
        }
        reviewClearedTallyVersion = tallyVersion;
        touch(now);
        events.add(new CampaignTransitioned(campaignId, status, status,
                "integrity review cleared final tally v" + tallyVersion));
    }

    // ---- configuration changes ----------------------------------------------------------

    public void reschedule(Instant newStartsAt, Instant newEndsAt, Instant now) {
        requireWindow(newStartsAt, newEndsAt);
        if (beforeStart(now)) {
            if (!newEndsAt.isAfter(now)) throw new LifecycleException("ends_at must be in the future");
            startsAt = newStartsAt;
            endsAt = newEndsAt;
        } else if (status == CampaignStatus.ACTIVE || status == CampaignStatus.PAUSED || status == CampaignStatus.SCHEDULED) {
            // Votes may already exist: only extending the end is allowed; shortening is END.
            if (!newStartsAt.equals(startsAt)) throw new LifecycleException("starts_at cannot change after the start");
            if (!newEndsAt.isAfter(endsAt)) throw new LifecycleException("ends_at can only be extended; use end to stop early");
            endsAt = newEndsAt;
        } else {
            throw new LifecycleException("cannot reschedule a campaign in status " + status);
        }
        touch(now);
        events.add(new VotingWindowChanged(campaignId, startsAt, endsAt));
    }

    /**
     * Before the start every rule can change. Once voting may have begun, what a vote is worth, costs and is limited to
     * stays as it is, so that all votes of a campaign count alike; the access policy can still be tightened or relaxed
     * in answer to fraud.
     */
    public void replaceRules(Rules newRules, Instant now) {
        if (status.closed()) throw new LifecycleException("rules cannot change after voting closed");
        requireRules(newRules);
        if (!beforeStart(now)) {
            var locked = rules.changesLockedByVoting(newRules);
            if (!locked.isEmpty()) {
                throw new LifecycleException("after voting has started only the access policy (min_identity, min_account_age_seconds, "
                        + "otp_max_age_seconds) can change, not " + String.join(", ", locked));
            }
        }
        rules = newRules;
        ruleSetVersion++;
        touch(now);
        events.add(new RuleSetReplaced(campaignId, ruleSetVersion, newRules));
    }

    public Candidate addCandidate(String candidateName, Instant now) {
        if (!beforeStart(now)) throw new LifecycleException("candidates can only be added before the campaign starts");
        Candidate c = addCandidateUnchecked(candidateName);
        touch(now);
        events.add(new CandidateAdded(campaignId, c.id(), c.name()));
        return c;
    }

    public void withdrawCandidate(UUID candidateId, Instant now) {
        if (status.closed()) throw new LifecycleException("voting is closed");
        Candidate c = candidates.stream().filter(x -> x.id().equals(candidateId)).findFirst()
                .orElseThrow(() -> new LifecycleException("unknown candidate " + candidateId));
        if (c.status() == CandidateStatus.WITHDRAWN) return;
        c.withdraw();
        touch(now);
        events.add(new CandidateWithdrawn(campaignId, candidateId));
    }

    /** Returns and clears the events recorded since the last call. */
    public List<CampaignEvent> pullEvents() {
        var out = List.copyOf(events);
        events.clear();
        return out;
    }

    // ---- helpers ------------------------------------------------------------------------

    private boolean beforeStart(Instant now) {
        return status == CampaignStatus.DRAFT || (status == CampaignStatus.SCHEDULED && now.isBefore(startsAt));
    }

    private Candidate addCandidateUnchecked(String candidateName) {
        String n = requireName(candidateName);
        if (candidates.stream().anyMatch(c -> c.name().equalsIgnoreCase(n)))
            throw new InvalidInputException("duplicate candidate name " + n);
        var c = Candidate.create(Uuid7.next(), n, candidates.size() + 1);
        candidates.add(c);
        return c;
    }

    private void move(CampaignStatus to, String reason, Instant now) {
        var from = status;
        status = to;
        touch(now);
        events.add(new CampaignTransitioned(campaignId, from, to, reason));
    }

    private void touch(Instant now) {
        snapshotVersion++;
        updatedAt = now;
    }

    private void expect(CampaignStatus expected, String command) {
        if (status != expected) throw new LifecycleException("cannot " + command + " a campaign in status " + status);
    }

    private long activeCandidates() {
        return candidates.stream().filter(c -> c.status() == CandidateStatus.ACTIVE).count();
    }

    private static void requireWindow(Instant startsAt, Instant endsAt) {
        if (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt))
            throw new InvalidInputException("ends_at must be after starts_at");
    }

    /**
     * A named IANA time zone, which Voting Core can load too. {@link ZoneId#of} alone also takes offsets ("+07:00",
     * "GMT+7"), and the JDK lists "SystemV/..." names that the IANA database does not have.
     */
    private static void requireTimezone(String tz) {
        if (tz == null || tz.startsWith("SystemV/") || !ZoneId.getAvailableZoneIds().contains(tz)) {
            throw new InvalidInputException("timezone must be the name of an IANA time zone, such as Asia/Ho_Chi_Minh; got " + tz);
        }
    }

    private static void requireRules(Rules r) {
        if (r == null) throw new InvalidInputException("rules are required");
        var v = r.violations();
        if (!v.isEmpty()) throw new InvalidInputException(String.join("; ", v));
    }

    private static String requireName(String n) {
        if (n == null || n.isBlank() || n.length() > 200) throw new InvalidInputException("name must be 1-200 characters");
        return n.strip();
    }

    // ---- accessors ----------------------------------------------------------------------

    public UUID id() { return campaignId; }
    public String name() { return name; }
    public CampaignStatus status() { return status; }
    public Instant startsAt() { return startsAt; }
    public Instant endsAt() { return endsAt; }
    public String timezone() { return timezone; }
    public long snapshotVersion() { return snapshotVersion; }
    public int ruleSetVersion() { return ruleSetVersion; }
    public Rules rules() { return rules; }
    public Integer finalTallyVersion() { return finalTallyVersion; }
    public String finalTallyChecksum() { return finalTallyChecksum; }
    public Instant finalizedAt() { return finalizedAt; }
    public Integer reviewClearedTallyVersion() { return reviewClearedTallyVersion; }
    public long version() { return version; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }

    public List<Candidate> candidates() {
        return candidates.stream().sorted(Comparator.comparingInt(Candidate::position)).toList();
    }
}
