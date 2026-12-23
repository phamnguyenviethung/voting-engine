package io.votee.campaign.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.votee.campaign.domain.event.CampaignTransitioned;
import io.votee.campaign.domain.event.CandidateAdded;
import io.votee.campaign.domain.event.RuleSetReplaced;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.exception.LifecycleException;

class CampaignTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    static final Instant START = T0.plusSeconds(3600);
    static final Instant END = T0.plusSeconds(7200);
    static final Duration GRACE = Duration.ofSeconds(10);
    static final Rules RULES = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null);

    static Campaign draft() {
        Campaign c = Campaign.draft("Best song", START, END, "Asia/Ho_Chi_Minh", RULES, List.of("A", "B"), T0);
        c.pullEvents();
        return c;
    }

    /** Target statuses of the transitions recorded since the last call. */
    static List<CampaignStatus> transitions(Campaign c) {
        return c.pullEvents().stream()
                .filter(CampaignTransitioned.class::isInstance).map(CampaignTransitioned.class::cast)
                .map(CampaignTransitioned::to).toList();
    }

    @Test
    void creationRecordsTheDraftTransitionAndTheFirstRuleSet() {
        Campaign c = Campaign.draft("Best song", START, END, "UTC", RULES, List.of("A"), T0);
        assertThat(c.pullEvents()).containsExactly(
                new CampaignTransitioned(c.id(), null, CampaignStatus.DRAFT, "created"),
                new RuleSetReplaced(c.id(), 1, RULES));
        assertThat(c.pullEvents()).isEmpty();
    }

    @Test
    void fullLifecycleIsTimeDriven() {
        Campaign c = draft();
        long v = c.snapshotVersion();
        c.schedule(T0);
        c.pullEvents();
        c.advance(START.minusMillis(1), GRACE);
        assertThat(transitions(c)).isEmpty();
        c.advance(START, GRACE);
        assertThat(transitions(c)).containsExactly(CampaignStatus.ACTIVE);
        c.pause(START.plusSeconds(1));
        c.resume(START.plusSeconds(2));
        assertThat(transitions(c)).containsExactly(CampaignStatus.PAUSED, CampaignStatus.ACTIVE);
        c.advance(END, GRACE);
        assertThat(transitions(c)).containsExactly(CampaignStatus.ENDED);
        c.advance(END.plus(GRACE).minusMillis(1), GRACE);
        assertThat(transitions(c)).isEmpty();
        c.advance(END.plus(GRACE), GRACE);
        assertThat(c.pullEvents()).singleElement()
                .isInstanceOfSatisfying(CampaignTransitioned.class, t -> assertThat(t.entersFinalizing()).isTrue());
        c.recordFinalTally(1, "abc", END.plusSeconds(20));
        assertThat(transitions(c)).containsExactly(CampaignStatus.FINALIZED);
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZED);
        assertThat(c.snapshotVersion()).isGreaterThan(v + 6);
    }

    @Test
    void scheduledCampaignWhoseWindowPassedEndsWithoutActivating() {
        Campaign c = draft();
        c.schedule(T0);
        c.pullEvents();
        c.advance(END.plusSeconds(1), GRACE);
        assertThat(transitions(c)).containsExactly(CampaignStatus.ENDED);
    }

    @Test
    void finalTallyIsIdempotentAndCorrectionsKeepFinalized() {
        Campaign c = draft();
        c.schedule(T0);
        c.advance(END.plus(GRACE), GRACE);
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZING);
        c.pullEvents();
        c.recordFinalTally(1, "v1", END.plus(GRACE));
        assertThat(transitions(c)).containsExactly(CampaignStatus.FINALIZED);
        c.recordFinalTally(1, "v1", END.plus(GRACE));
        assertThat(c.pullEvents()).isEmpty();
        c.recordFinalTally(2, "v2", END.plus(GRACE));
        assertThat(c.pullEvents()).singleElement().isInstanceOfSatisfying(CampaignTransitioned.class, t -> {
            assertThat(t.from()).isEqualTo(CampaignStatus.FINALIZED);
            assertThat(t.to()).isEqualTo(CampaignStatus.FINALIZED);
            assertThat(t.reason()).contains("corrected");
            assertThat(t.entersFinalizing()).isFalse();
        });
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZED);
        assertThat(c.finalTallyVersion()).isEqualTo(2);
    }

    @Test
    void invalidTransitionsAreRejected() {
        Campaign c = draft();
        assertThatThrownBy(() -> c.pause(T0)).isInstanceOf(LifecycleException.class);
        assertThatThrownBy(() -> c.recordFinalTally(1, "x", T0)).isInstanceOf(LifecycleException.class);
        c.schedule(T0);
        assertThatThrownBy(() -> c.schedule(T0)).isInstanceOf(LifecycleException.class);
        c.advance(START, GRACE);
        assertThatThrownBy(() -> c.cancel(START, "late")).isInstanceOf(LifecycleException.class);
    }

    @Test
    void windowCanOnlyBeExtendedOnceVotingStarted() {
        Campaign c = draft();
        c.schedule(T0);
        c.advance(START, GRACE);
        assertThatThrownBy(() -> c.reschedule(START, END.minusSeconds(1), START)).hasMessageContaining("extended");
        assertThatThrownBy(() -> c.reschedule(START.minusSeconds(1), END.plusSeconds(1), START)).hasMessageContaining("starts_at");
        c.reschedule(START, END.plusSeconds(60), START);
        assertThat(c.endsAt()).isEqualTo(END.plusSeconds(60));
    }

    @Test
    void earlyEndCutsTheWindowAtNow() {
        Campaign c = draft();
        c.schedule(T0);
        c.advance(START, GRACE);
        Instant now = START.plusSeconds(100);
        c.endEarly(now, "fraud investigation");
        assertThat(c.status()).isEqualTo(CampaignStatus.ENDED);
        assertThat(c.endsAt()).isEqualTo(now);
    }

    @Test
    void candidatesAreFixedOnceVotingStarts() {
        Campaign c = draft();
        c.schedule(T0);
        c.pullEvents();
        Candidate added = c.addCandidate("C", T0);
        assertThat(c.pullEvents()).containsExactly(new CandidateAdded(c.id(), added.id(), "C"));
        assertThatThrownBy(() -> c.addCandidate("A", T0)).isInstanceOf(InvalidInputException.class);
        c.advance(START, GRACE);
        assertThatThrownBy(() -> c.addCandidate("D", START)).isInstanceOf(LifecycleException.class);
        c.withdrawCandidate(c.candidates().getFirst().id(), START);
        assertThat(c.candidates().getFirst().status()).isEqualTo(CandidateStatus.WITHDRAWN);
        c.pullEvents();
        c.withdrawCandidate(c.candidates().getFirst().id(), START);
        assertThat(c.pullEvents()).as("withdrawing twice is a no-op").isEmpty();
    }

    @Test
    void aReviewPeriodKeepsTheResultProvisionalUntilItPasses() {
        var reviewed = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null, MinIdentity.ACCOUNT, 0, 0, 3600);
        Campaign c = Campaign.draft("Reviewed", START, END, "UTC", reviewed, List.of("A"), T0);
        c.schedule(T0);
        c.advance(END.plus(GRACE), GRACE);
        Instant finalized = END.plus(GRACE).plusSeconds(5);
        c.recordFinalTally(1, "v1", finalized);
        assertThat(c.finalizedAt()).isEqualTo(finalized);
        c.pullEvents();

        c.advance(finalized.plusSeconds(3599), GRACE);
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZED);
        c.recordFinalTally(2, "v2", finalized.plusSeconds(100)); // a correction during the review
        assertThat(c.finalizedAt()).as("corrections do not restart the review").isEqualTo(finalized);
        c.pullEvents();
        c.advance(finalized.plusSeconds(3600), GRACE);
        assertThat(c.status()).as("no clearance yet").isEqualTo(CampaignStatus.FINALIZED);
        c.recordReviewClearance(1, finalized.plusSeconds(3600));
        c.advance(finalized.plusSeconds(3600), GRACE);
        assertThat(c.status()).as("the clearance is of a superseded version").isEqualTo(CampaignStatus.FINALIZED);
        c.pullEvents();
        c.recordReviewClearance(2, finalized.plusSeconds(3601));
        assertThat(transitions(c)).containsExactly(CampaignStatus.FINALIZED); // audited
        c.recordReviewClearance(2, finalized.plusSeconds(3601));
        assertThat(c.pullEvents()).as("a duplicate clearance is a no-op").isEmpty();
        c.advance(finalized.plusSeconds(3601), GRACE);
        assertThat(transitions(c)).containsExactly(CampaignStatus.CERTIFIED);
        assertThat(c.status().closed()).isTrue();

        c.recordFinalTally(3, "v3", finalized.plusSeconds(4000)); // a later correction keeps CERTIFIED
        assertThat(transitions(c)).containsExactly(CampaignStatus.CERTIFIED);
        assertThat(c.finalTallyVersion()).isEqualTo(3);
        c.recordReviewClearance(3, finalized.plusSeconds(4001)); // late clearance after certification
        assertThat(c.pullEvents()).isEmpty();
        Campaign open = draft();
        assertThatThrownBy(() -> open.recordReviewClearance(1, T0)).isInstanceOf(LifecycleException.class);

        Campaign plain = draft(); // no review period: FINALIZED is final
        plain.schedule(T0);
        plain.advance(END.plus(GRACE), GRACE);
        plain.recordFinalTally(1, "v1", END.plus(GRACE));
        plain.advance(END.plus(Duration.ofDays(60)), GRACE);
        assertThat(plain.status()).isEqualTo(CampaignStatus.FINALIZED);

        var tooLong = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null, MinIdentity.ACCOUNT, 0, 0, Rules.MAX_REVIEW_PERIOD_SECONDS + 1);
        assertThatThrownBy(() -> Campaign.draft("x", START, END, "UTC", tooLong, List.of(), T0))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("review_period_seconds");
    }

    @Test
    void onlyTheAccessPolicyChangesOnceVotingHasStarted() {
        Campaign c = draft();
        c.schedule(T0);
        var worthMore = new Rules(10, null, QuotaPeriod.DAY, 5, 50, 0, 0, null);
        // SCHEDULED at starts_at already accepts votes, even if the scheduler has not activated the campaign yet
        assertThatThrownBy(() -> c.replaceRules(worthMore, START)).isInstanceOf(LifecycleException.class).hasMessageContaining("not free_vote_points");
        c.advance(START, GRACE);
        c.pullEvents();
        for (Rules changed : List.of(worthMore,
                new Rules(11, null, QuotaPeriod.DAY, 5, 1, 0, 0, null),
                new Rules(10, 3, QuotaPeriod.DAY, 5, 1, 0, 0, null),
                new Rules(10, null, QuotaPeriod.CAMPAIGN, 5, 1, 0, 0, null),
                new Rules(10, null, QuotaPeriod.DAY, 6, 1, 0, 0, null),
                new Rules(10, null, QuotaPeriod.DAY, 5, 1, 100, 10, null),
                new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, 7),
                new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null, null, 0, 60, 0),
                new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null, null, 0, 0, 60))) {
            assertThatThrownBy(() -> c.replaceRules(changed, START)).as(changed.toString()).isInstanceOf(LifecycleException.class);
        }
        assertThat(c.rules()).isEqualTo(RULES);
        assertThat(c.pullEvents()).isEmpty();

        int before = c.ruleSetVersion();
        var stricter = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null, MinIdentity.VERIFIED_ACCOUNT, 86_400, 0, 0, 300);
        c.replaceRules(stricter, START);
        assertThat(c.pullEvents()).containsExactly(new RuleSetReplaced(c.id(), before + 1, stricter));
        c.pause(START);
        assertThatThrownBy(() -> c.replaceRules(worthMore, START)).isInstanceOf(LifecycleException.class);
    }

    @Test
    void rulesAreValidatedLikeVotingCore() {
        var paidWithoutPoints = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 100, 0, null);
        assertThatThrownBy(() -> Campaign.draft("x", START, END, "UTC", paidWithoutPoints, List.of(), T0))
                .isInstanceOf(InvalidInputException.class).hasMessageContaining("paid_vote_points");
        assertThatThrownBy(() -> Campaign.draft("x", START, END, "Mars/Base", RULES, List.of(), T0))
                .isInstanceOf(InvalidInputException.class);
        Campaign c = draft();
        int before = c.ruleSetVersion();
        var newRules = new Rules(20, 5, QuotaPeriod.CAMPAIGN, 5, 1, 100, 10, 50);
        c.replaceRules(newRules, T0);
        assertThat(c.ruleSetVersion()).isEqualTo(before + 1);
        assertThat(c.pullEvents()).containsExactly(new RuleSetReplaced(c.id(), before + 1, newRules));
    }
}
