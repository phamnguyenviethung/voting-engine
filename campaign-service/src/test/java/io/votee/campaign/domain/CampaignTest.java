package io.votee.campaign.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class CampaignTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
    static final Instant START = T0.plusSeconds(3600);
    static final Instant END = T0.plusSeconds(7200);
    static final Duration GRACE = Duration.ofSeconds(10);
    static final Rules RULES = new Rules(10, null, QuotaPeriod.DAY, 5, 1, 0, 0, null);

    static Campaign draft() {
        return Campaign.draft("Best song", START, END, "Asia/Ho_Chi_Minh", RULES, List.of("A", "B"), T0);
    }

    @Test
    void fullLifecycleIsTimeDriven() {
        Campaign c = draft();
        long v = c.snapshotVersion();
        c.schedule(T0);
        assertThat(c.advance(START.minusMillis(1), GRACE)).isEmpty();
        assertThat(c.advance(START, GRACE)).extracting(Transition::to).containsExactly(CampaignStatus.ACTIVE);
        c.pause(START.plusSeconds(1));
        c.resume(START.plusSeconds(2));
        assertThat(c.advance(END, GRACE)).extracting(Transition::to).containsExactly(CampaignStatus.ENDED);
        assertThat(c.advance(END.plus(GRACE).minusMillis(1), GRACE)).isEmpty();
        assertThat(c.advance(END.plus(GRACE), GRACE)).extracting(Transition::to).containsExactly(CampaignStatus.FINALIZING);
        assertThat(c.recordFinalTally(1, "abc", END.plusSeconds(20))).isPresent();
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZED);
        assertThat(c.snapshotVersion()).isGreaterThan(v + 6);
    }

    @Test
    void scheduledCampaignWhoseWindowPassedEndsWithoutActivating() {
        Campaign c = draft();
        c.schedule(T0);
        assertThat(c.advance(END.plusSeconds(1), GRACE)).extracting(Transition::to).containsExactly(CampaignStatus.ENDED);
    }

    @Test
    void finalTallyIsIdempotentAndCorrectionsKeepFinalized() {
        Campaign c = draft();
        c.schedule(T0);
        c.advance(END.plus(GRACE), GRACE);
        assertThat(c.status()).isEqualTo(CampaignStatus.FINALIZING);
        assertThat(c.recordFinalTally(1, "v1", END.plus(GRACE))).isPresent();
        assertThat(c.recordFinalTally(1, "v1", END.plus(GRACE))).isEmpty();
        assertThat(c.recordFinalTally(2, "v2", END.plus(GRACE))).hasValueSatisfying(t -> assertThat(t.reason()).contains("corrected"));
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
        c.addCandidate("C", T0);
        assertThatThrownBy(() -> c.addCandidate("A", T0)).isInstanceOf(InvalidInputException.class);
        c.advance(START, GRACE);
        assertThatThrownBy(() -> c.addCandidate("D", START)).isInstanceOf(LifecycleException.class);
        c.withdrawCandidate(c.candidates().getFirst().id(), START);
        assertThat(c.candidates().getFirst().status()).isEqualTo(Candidate.Status.WITHDRAWN);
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
        c.replaceRules(new Rules(20, 5, QuotaPeriod.CAMPAIGN, 5, 1, 100, 10, 50), T0);
        assertThat(c.ruleSetVersion()).isEqualTo(before + 1);
    }
}
