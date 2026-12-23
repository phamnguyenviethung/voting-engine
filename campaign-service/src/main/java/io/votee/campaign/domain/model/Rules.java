package io.votee.campaign.domain.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Voting rules (value object, versioned with the campaign). Mirrors voting.Rules in Voting
 * Core; the validation here must accept nothing that Voting Core would reject.
 * {@code minAccountAgeSeconds} (0: none) is how old an account must be to vote, against last-minute account
 * farms. {@code rankingFreezeSeconds} (0: never) freezes the public live ranking that long before the end.
 * {@code reviewPeriodSeconds} (0: none) keeps the final tally provisional that long so fraud can be reviewed before
 * the result becomes official (CERTIFIED). {@code otpMaxAgeSeconds} (0: off) requires an Email OTP step-up
 * proof in the caller's token within that many seconds of voting.
 */
public record Rules(
        int freeVotesPerPeriod,
        Integer freeVotesPerCandidatePerPeriod,
        QuotaPeriod quotaPeriod,
        int maxVotesPerRequest,
        int freeVotePoints,
        int paidVotePrice,
        int paidVotePoints,
        Integer paidVotesPerPeriod,
        MinIdentity minIdentity,
        int minAccountAgeSeconds,
        int rankingFreezeSeconds,
        int reviewPeriodSeconds,
        int otpMaxAgeSeconds) {

    public static final int MAX_VOTES_PER_REQUEST = 1000;
    /** One year: the longest account age a campaign may require. */
    public static final int MAX_MIN_ACCOUNT_AGE_SECONDS = 31_536_000;
    /** Thirty days: the longest stretch before the end in which the public ranking may be frozen. */
    public static final int MAX_RANKING_FREEZE_SECONDS = 2_592_000;
    /** Thirty days: the longest review between the final tally and the official result. */
    public static final int MAX_REVIEW_PERIOD_SECONDS = 2_592_000;
    /** Thirty days: the longest step-up Email OTP freshness window a campaign may configure. */
    public static final int MAX_OTP_MAX_AGE_SECONDS = 2_592_000;

    /** An unset access policy defaults to ACCOUNT. */
    public Rules {
        if (minIdentity == null) minIdentity = MinIdentity.ACCOUNT;
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, null, 0, 0, 0, 0);
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod, MinIdentity minIdentity) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity, 0, 0, 0, 0);
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod, MinIdentity minIdentity, int minAccountAgeSeconds,
                 int rankingFreezeSeconds, int reviewPeriodSeconds) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity, minAccountAgeSeconds,
                rankingFreezeSeconds, reviewPeriodSeconds, 0);
    }

    /** The rules that differ in {@code next} although they may not change once voting has started, by their API name. */
    List<String> changesLockedByVoting(Rules next) {
        var changed = new ArrayList<String>();
        if (freeVotesPerPeriod != next.freeVotesPerPeriod) changed.add("free_votes_per_period");
        if (!Objects.equals(freeVotesPerCandidatePerPeriod, next.freeVotesPerCandidatePerPeriod))
            changed.add("free_votes_per_candidate_per_period");
        if (quotaPeriod != next.quotaPeriod) changed.add("quota_period");
        if (maxVotesPerRequest != next.maxVotesPerRequest) changed.add("max_votes_per_request");
        if (freeVotePoints != next.freeVotePoints) changed.add("free_vote_points");
        if (paidVotePrice != next.paidVotePrice) changed.add("paid_vote_price");
        if (paidVotePoints != next.paidVotePoints) changed.add("paid_vote_points");
        if (!Objects.equals(paidVotesPerPeriod, next.paidVotesPerPeriod)) changed.add("paid_votes_per_period");
        if (rankingFreezeSeconds != next.rankingFreezeSeconds) changed.add("ranking_freeze_seconds");
        if (reviewPeriodSeconds != next.reviewPeriodSeconds) changed.add("review_period_seconds");
        return changed;
    }

    public List<String> violations() {
        var v = new ArrayList<String>();
        if (freeVotesPerPeriod < 0) v.add("free_votes_per_period must be >= 0");
        if (freeVotesPerCandidatePerPeriod != null && freeVotesPerCandidatePerPeriod < 0)
            v.add("free_votes_per_candidate_per_period must be >= 0");
        if (quotaPeriod == null) v.add("quota_period is required");
        if (maxVotesPerRequest < 1 || maxVotesPerRequest > MAX_VOTES_PER_REQUEST)
            v.add("max_votes_per_request must be between 1 and " + MAX_VOTES_PER_REQUEST);
        if (freeVotePoints < 1 || freeVotePoints > 1000) v.add("free_vote_points must be between 1 and 1000");
        if (paidVotePrice < 0 || paidVotePrice > 1_000_000) v.add("paid_vote_price must be between 0 and 1000000");
        if (paidVotePrice > 0 && (paidVotePoints < 1 || paidVotePoints > 1000))
            v.add("paid_vote_points must be between 1 and 1000 when paid voting is enabled");
        if (paidVotesPerPeriod != null && paidVotesPerPeriod < 0) v.add("paid_votes_per_period must be >= 0");
        if (minAccountAgeSeconds < 0 || minAccountAgeSeconds > MAX_MIN_ACCOUNT_AGE_SECONDS)
            v.add("min_account_age_seconds must be between 0 and " + MAX_MIN_ACCOUNT_AGE_SECONDS);
        if (rankingFreezeSeconds < 0 || rankingFreezeSeconds > MAX_RANKING_FREEZE_SECONDS)
            v.add("ranking_freeze_seconds must be between 0 and " + MAX_RANKING_FREEZE_SECONDS);
        if (reviewPeriodSeconds < 0 || reviewPeriodSeconds > MAX_REVIEW_PERIOD_SECONDS)
            v.add("review_period_seconds must be between 0 and " + MAX_REVIEW_PERIOD_SECONDS);
        if (otpMaxAgeSeconds < 0 || otpMaxAgeSeconds > MAX_OTP_MAX_AGE_SECONDS)
            v.add("otp_max_age_seconds must be between 0 and " + MAX_OTP_MAX_AGE_SECONDS);
        return v;
    }
}
