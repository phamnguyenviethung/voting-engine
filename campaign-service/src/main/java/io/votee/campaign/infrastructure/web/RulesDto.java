package io.votee.campaign.infrastructure.web;

import io.votee.campaign.domain.model.MinIdentity;
import io.votee.campaign.domain.model.QuotaPeriod;
import io.votee.campaign.domain.model.Rules;

/** JSON shape of a rule set in the admin API. */
record RulesDto(
        int freeVotesPerPeriod,
        Integer freeVotesPerCandidatePerPeriod,
        QuotaPeriod quotaPeriod,
        int maxVotesPerRequest,
        int freeVotePoints,
        int paidVotePrice,
        int paidVotePoints,
        Integer paidVotesPerPeriod,
        MinIdentity minIdentity) {

    static RulesDto of(Rules r) {
        return new RulesDto(r.freeVotesPerPeriod(), r.freeVotesPerCandidatePerPeriod(), r.quotaPeriod(),
                r.maxVotesPerRequest(), r.freeVotePoints(), r.paidVotePrice(), r.paidVotePoints(), r.paidVotesPerPeriod(), r.minIdentity());
    }

    Rules toDomain() {
        return new Rules(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest,
                freeVotePoints, paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity);
    }
}
