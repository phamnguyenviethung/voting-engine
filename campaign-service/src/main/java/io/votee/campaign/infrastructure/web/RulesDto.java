package io.votee.campaign.infrastructure.web;

import io.votee.campaign.domain.model.MinIdentity;
import io.votee.campaign.domain.model.QuotaPeriod;
import io.votee.campaign.domain.model.Rules;

/** JSON shape of a rule set in the admin API. The account age, ranking freeze, review period and OTP max-age fields are optional; absent means 0 (off). */
record RulesDto(
        int freeVotesPerPeriod,
        Integer freeVotesPerCandidatePerPeriod,
        QuotaPeriod quotaPeriod,
        int maxVotesPerRequest,
        int freeVotePoints,
        int paidVotePrice,
        int paidVotePoints,
        Integer paidVotesPerPeriod,
        MinIdentity minIdentity,
        Integer minAccountAgeSeconds,
        Integer rankingFreezeSeconds,
        Integer reviewPeriodSeconds,
        Integer otpMaxAgeSeconds) {

    static RulesDto of(Rules r) {
        return new RulesDto(r.freeVotesPerPeriod(), r.freeVotesPerCandidatePerPeriod(), r.quotaPeriod(),
                r.maxVotesPerRequest(), r.freeVotePoints(), r.paidVotePrice(), r.paidVotePoints(), r.paidVotesPerPeriod(), r.minIdentity(),
                r.minAccountAgeSeconds(), r.rankingFreezeSeconds(), r.reviewPeriodSeconds(), r.otpMaxAgeSeconds());
    }

    Rules toDomain() {
        return new Rules(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest,
                freeVotePoints, paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity,
                minAccountAgeSeconds == null ? 0 : minAccountAgeSeconds, rankingFreezeSeconds == null ? 0 : rankingFreezeSeconds,
                reviewPeriodSeconds == null ? 0 : reviewPeriodSeconds, otpMaxAgeSeconds == null ? 0 : otpMaxAgeSeconds);
    }
}
