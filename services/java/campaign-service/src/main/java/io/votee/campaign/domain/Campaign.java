package io.votee.campaign.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Version;

import io.votee.platform.Uuid7;

/**
 * Campaign aggregate. All lifecycle rules live here as plain methods taking the database clock
 * ({@code now}), so they are unit-testable without Spring. Every change that Voting Core must
 * see increments {@code snapshotVersion}; Voting Core applies only newer snapshots.
 *
 * <p>Concurrency: {@code @Version} gives optimistic locking for concurrent admin commands; the
 * scheduler additionally locks due rows with {@code FOR UPDATE SKIP LOCKED}.
 */
@Entity
public class Campaign {

    @Id
    private UUID campaignId;
    private String name;
    @Enumerated(EnumType.STRING)
    private CampaignStatus status;
    private Instant startsAt;
    private Instant endsAt;
    private String timezone;
    private long snapshotVersion;
    private int ruleSetVersion;
    @Embedded
    private Rules rules;
    private Integer finalTallyVersion;
    private String finalTallyChecksum;
    @Version
    private long version;
    private Instant createdAt;
    private Instant updatedAt;

    @OneToMany(mappedBy = "campaign", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<Candidate> candidates = new ArrayList<>();

    protected Campaign() {}

    public static Campaign draft(String name, Instant startsAt, Instant endsAt, String timezone, Rules rules,
                                 List<String> candidateNames, Instant now) {
        requireWindow(startsAt, endsAt);
        if (!endsAt.isAfter(now)) throw new InvalidInputException("ends_at must be in the future");
        requireTimezone(timezone);
        requireRules(rules);
        var c = new Campaign();
        c.campaignId = Uuid7.next();
        c.name = requireName(name);
        c.status = CampaignStatus.DRAFT;
        c.startsAt = startsAt;
        c.endsAt = endsAt;
        c.timezone = timezone;
        c.rules = rules;
        c.snapshotVersion = 1;
        c.ruleSetVersion = 1;
        c.createdAt = now;
        c.updatedAt = now;
        for (String n : candidateNames) {
            c.addCandidateUnchecked(n);
        }
        return c;
    }

    // ---- lifecycle commands -------------------------------------------------------------

    public Transition schedule(Instant now) {
        expect(CampaignStatus.DRAFT, "schedule");
        if (activeCandidates() == 0) throw new LifecycleException("a campaign needs at least one active candidate");
        if (!endsAt.isAfter(now)) throw new LifecycleException("ends_at is in the past");
        return move(CampaignStatus.SCHEDULED, "scheduled", now);
    }

    public Transition pause(Instant now) {
        expect(CampaignStatus.ACTIVE, "pause");
        return move(CampaignStatus.PAUSED, "paused", now);
    }

    public Transition resume(Instant now) {
        expect(CampaignStatus.PAUSED, "resume");
        if (!now.isBefore(endsAt)) throw new LifecycleException("the voting window is over");
        return move(CampaignStatus.ACTIVE, "resumed", now);
    }

    /** Ends voting before ends_at. The window is cut at {@code now}; this is audited. */
    public Transition endEarly(Instant now, String reason) {
        if (status != CampaignStatus.ACTIVE && status != CampaignStatus.PAUSED)
            throw new LifecycleException("cannot end a campaign in status " + status);
        if (now.isBefore(endsAt)) {
            endsAt = now.isAfter(startsAt) ? now : startsAt.plusMillis(1);
        }
        return move(CampaignStatus.ENDED, "ended early: " + reason, now);
    }

    public Transition cancel(Instant now, String reason) {
        boolean beforeStart = status == CampaignStatus.SCHEDULED && now.isBefore(startsAt);
        if (status != CampaignStatus.DRAFT && !beforeStart)
            throw new LifecycleException("only draft campaigns or scheduled campaigns before their start can be cancelled");
        return move(CampaignStatus.CANCELLED, "cancelled: " + reason, now);
    }

    /**
     * Applies time-driven transitions that are due at {@code now}: SCHEDULED → ACTIVE at
     * starts_at, ACTIVE/PAUSED/SCHEDULED → ENDED at ends_at, ENDED → FINALIZING once
     * {@code grace} has passed (grace must exceed Voting Core's transaction timeout, ADR-0005).
     */
    public List<Transition> advance(Instant now, Duration grace) {
        var out = new ArrayList<Transition>();
        if (status == CampaignStatus.SCHEDULED && !now.isBefore(startsAt) && now.isBefore(endsAt)) {
            out.add(move(CampaignStatus.ACTIVE, "starts_at reached", now));
        }
        if ((status == CampaignStatus.SCHEDULED || status == CampaignStatus.ACTIVE || status == CampaignStatus.PAUSED)
                && !now.isBefore(endsAt)) {
            out.add(move(CampaignStatus.ENDED, "ends_at reached", now));
        }
        if (status == CampaignStatus.ENDED && !now.isBefore(endsAt.plus(grace))) {
            out.add(move(CampaignStatus.FINALIZING, "closing barrier passed", now));
        }
        return out;
    }

    /**
     * Records a final tally from Voting Core. Idempotent: an older or equal version is ignored.
     * A newer version on a FINALIZED campaign is a correction.
     */
    public Optional<Transition> recordFinalTally(int tallyVersion, String checksum, Instant now) {
        if (status != CampaignStatus.FINALIZING && status != CampaignStatus.FINALIZED) {
            throw new LifecycleException("final tally received for campaign in status " + status);
        }
        if (finalTallyVersion != null && tallyVersion <= finalTallyVersion) {
            return Optional.empty();
        }
        finalTallyVersion = tallyVersion;
        finalTallyChecksum = checksum;
        if (status == CampaignStatus.FINALIZING) {
            return Optional.of(move(CampaignStatus.FINALIZED, "final tally v" + tallyVersion + " " + checksum, now));
        }
        touch(now);
        return Optional.of(new Transition(status, status, "final tally corrected to v" + tallyVersion + " " + checksum));
    }

    // ---- configuration changes ----------------------------------------------------------

    public void reschedule(Instant newStartsAt, Instant newEndsAt, Instant now) {
        requireWindow(newStartsAt, newEndsAt);
        boolean beforeStart = status == CampaignStatus.DRAFT
                || (status == CampaignStatus.SCHEDULED && now.isBefore(startsAt));
        if (beforeStart) {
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
    }

    public void replaceRules(Rules newRules, Instant now) {
        if (status.closed()) throw new LifecycleException("rules cannot change after voting closed");
        requireRules(newRules);
        rules = newRules;
        ruleSetVersion++;
        touch(now);
    }

    public Candidate addCandidate(String candidateName, Instant now) {
        boolean beforeStart = status == CampaignStatus.DRAFT
                || (status == CampaignStatus.SCHEDULED && now.isBefore(startsAt));
        if (!beforeStart) throw new LifecycleException("candidates can only be added before the campaign starts");
        Candidate c = addCandidateUnchecked(candidateName);
        touch(now);
        return c;
    }

    public void withdrawCandidate(UUID candidateId, Instant now) {
        if (status.closed()) throw new LifecycleException("voting is closed");
        Candidate c = candidates.stream().filter(x -> x.id().equals(candidateId)).findFirst()
                .orElseThrow(() -> new LifecycleException("unknown candidate " + candidateId));
        if (c.status() == Candidate.Status.WITHDRAWN) return;
        c.withdraw();
        touch(now);
    }

    // ---- helpers ------------------------------------------------------------------------

    private Candidate addCandidateUnchecked(String candidateName) {
        String n = requireName(candidateName);
        if (candidates.stream().anyMatch(c -> c.name().equalsIgnoreCase(n)))
            throw new InvalidInputException("duplicate candidate name " + n);
        var c = new Candidate(Uuid7.next(), this, n, candidates.size() + 1);
        candidates.add(c);
        return c;
    }

    private Transition move(CampaignStatus to, String reason, Instant now) {
        var t = new Transition(status, to, reason);
        status = to;
        touch(now);
        return t;
    }

    private void touch(Instant now) {
        snapshotVersion++;
        updatedAt = now;
    }

    private void expect(CampaignStatus expected, String command) {
        if (status != expected) throw new LifecycleException("cannot " + command + " a campaign in status " + status);
    }

    private long activeCandidates() {
        return candidates.stream().filter(c -> c.status() == Candidate.Status.ACTIVE).count();
    }

    private static void requireWindow(Instant startsAt, Instant endsAt) {
        if (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt))
            throw new InvalidInputException("ends_at must be after starts_at");
    }

    private static void requireTimezone(String tz) {
        try {
            ZoneId.of(tz);
        } catch (RuntimeException e) {
            throw new InvalidInputException("invalid timezone " + tz);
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
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }

    public List<Candidate> candidates() {
        return candidates.stream().sorted(Comparator.comparingInt(Candidate::position)).toList();
    }
}
