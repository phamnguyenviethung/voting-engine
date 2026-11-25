package io.votee.campaign.domain.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Voting rules (value object, versioned with the campaign). Mirrors voting.Rules in Voting
 * Core; the validation here must accept nothing that Voting Core would reject.
 * {@code minAccountAgeSeconds} (0: none) is how old an account must be to vote, against last-minute account
 * farms. {@code rankingFreezeSeconds} (0: never) freezes the public live ranking that long before the end.
 * {@code reviewPeriodSeconds} (0: none) keeps the final tally provisional that long so fraud can be reviewed before
 * the result becomes official (CERTIFIED, ADR-0017).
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
        int reviewPeriodSeconds) {

    public static final int MAX_VOTES_PER_REQUEST = 1000;
    /** One year: the longest account age a campaign may require. */
    public static final int MAX_MIN_ACCOUNT_AGE_SECONDS = 31_536_000;
    /** Thirty days: the longest stretch before the end in which the public ranking may be frozen. */
    public static final int MAX_RANKING_FREEZE_SECONDS = 2_592_000;
    /** Thirty days: the longest review between the final tally and the official result. */
    public static final int MAX_REVIEW_PERIOD_SECONDS = 2_592_000;

    /** An unset access policy defaults to ACCOUNT for a campaign with paid votes and GUEST otherwise. */
    public Rules {
        if (minIdentity == null) minIdentity = paidVotePrice > 0 ? MinIdentity.ACCOUNT : MinIdentity.GUEST;
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, null, 0, 0, 0);
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod, MinIdentity minIdentity) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity, 0, 0, 0);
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
        if (paidVotePrice > 0 && minIdentity == MinIdentity.GUEST)
            v.add("min_identity must be ACCOUNT or VERIFIED_ACCOUNT when paid voting is enabled: guests cannot vote in a paid campaign");
        if (minAccountAgeSeconds < 0 || minAccountAgeSeconds > MAX_MIN_ACCOUNT_AGE_SECONDS)
            v.add("min_account_age_seconds must be between 0 and " + MAX_MIN_ACCOUNT_AGE_SECONDS);
        else if (minAccountAgeSeconds > 0 && minIdentity == MinIdentity.GUEST)
            v.add("min_identity must be ACCOUNT or VERIFIED_ACCOUNT when min_account_age_seconds is set: a guest has no account age");
        if (rankingFreezeSeconds < 0 || rankingFreezeSeconds > MAX_RANKING_FREEZE_SECONDS)
            v.add("ranking_freeze_seconds must be between 0 and " + MAX_RANKING_FREEZE_SECONDS);
        if (reviewPeriodSeconds < 0 || reviewPeriodSeconds > MAX_REVIEW_PERIOD_SECONDS)
            v.add("review_period_seconds must be between 0 and " + MAX_REVIEW_PERIOD_SECONDS);
        return v;
    }
}
