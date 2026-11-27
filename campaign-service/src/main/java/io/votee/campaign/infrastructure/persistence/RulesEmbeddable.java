package io.votee.campaign.infrastructure.persistence;

import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

import io.votee.campaign.domain.model.MinIdentity;
import io.votee.campaign.domain.model.QuotaPeriod;
import io.votee.campaign.domain.model.Rules;

/** Rule columns of the {@code campaign} table. */
@Embeddable
record RulesEmbeddable(
        int freeVotesPerPeriod,
        Integer freeVotesPerCandidatePerPeriod,
        @Enumerated(EnumType.STRING) QuotaPeriod quotaPeriod,
        int maxVotesPerRequest,
        int freeVotePoints,
        int paidVotePrice,
        int paidVotePoints,
        Integer paidVotesPerPeriod,
        @Enumerated(EnumType.STRING) MinIdentity minIdentity,
        int minAccountAgeSeconds,
        int rankingFreezeSeconds,
        int reviewPeriodSeconds,
        int otpMaxAgeSeconds) {

    static RulesEmbeddable of(Rules r) {
        return new RulesEmbeddable(r.freeVotesPerPeriod(), r.freeVotesPerCandidatePerPeriod(), r.quotaPeriod(),
                r.maxVotesPerRequest(), r.freeVotePoints(), r.paidVotePrice(), r.paidVotePoints(), r.paidVotesPerPeriod(), r.minIdentity(),
                r.minAccountAgeSeconds(), r.rankingFreezeSeconds(), r.reviewPeriodSeconds(), r.otpMaxAgeSeconds());
    }

    Rules toDomain() {
        return new Rules(freeVotesPerPeriod, freeVotesPerCandidatePerPeriod, quotaPeriod, maxVotesPerRequest,
                freeVotePoints, paidVotePrice, paidVotePoints, paidVotesPerPeriod, minIdentity, minAccountAgeSeconds,
                rankingFreezeSeconds, reviewPeriodSeconds, otpMaxAgeSeconds);
    }
}
