package io.votee.campaign.domain.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Voting rules (value object, versioned with the campaign). Mirrors voting.Rules in Voting
 * Core; the validation here must accept nothing that Voting Core would reject.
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
        MinIdentity minIdentity) {

    public static final int MAX_VOTES_PER_REQUEST = 1000;

    /** An unset access policy defaults to ACCOUNT for a campaign with paid votes and GUEST otherwise. */
    public Rules {
        if (minIdentity == null) minIdentity = paidVotePrice > 0 ? MinIdentity.ACCOUNT : MinIdentity.GUEST;
    }

    public Rules(int freeVotesPerPeriod, Integer freeVotesPerCandidatePerPeriod, QuotaPeriod quotaPeriod,
                 int maxVotesPerRequest, int freeVotePoints, int paidVotePrice, int paidVotePoints,
                 Integer paidVotesPerPeriod) {
        this(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest, freeVotePoints,
                paidVotePrice, paidVotePoints, paidVotesPerPeriod, null);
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
        return v;
    }
}
