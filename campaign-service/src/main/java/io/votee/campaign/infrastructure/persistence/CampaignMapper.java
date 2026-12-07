package io.votee.campaign.infrastructure.persistence;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.model.Candidate;

/** Converts between the Campaign aggregate and its persistence model. */
final class CampaignMapper {
    private CampaignMapper() {}

    static Campaign toDomain(CampaignJpaEntity e) {
        return Campaign.rehydrate(e.campaignId, e.name, e.status, e.startsAt, e.endsAt, e.timezone, e.snapshotVersion,
                e.ruleSetVersion, e.rules.toDomain(), e.finalTallyVersion, e.finalTallyChecksum, e.finalizedAt,
                e.reviewClearedTallyVersion, e.version,
                e.createdAt, e.updatedAt,
                e.candidates.stream().map(c -> Candidate.rehydrate(c.candidateId, c.name, c.status, c.position)).toList());
    }

    static CampaignJpaEntity newEntity(Campaign c) {
        var e = new CampaignJpaEntity(c.id(), c.name(), c.timezone(), c.createdAt());
        copyState(c, e);
        return e;
    }

    /** Copies mutable state onto a (managed) entity. Candidates are matched by id; none is ever removed. */
    static void copyState(Campaign c, CampaignJpaEntity e) {
        e.status = c.status();
        e.startsAt = c.startsAt();
        e.endsAt = c.endsAt();
        e.snapshotVersion = c.snapshotVersion();
        e.ruleSetVersion = c.ruleSetVersion();
        e.rules = RulesEmbeddable.of(c.rules());
        e.finalTallyVersion = c.finalTallyVersion();
        e.finalTallyChecksum = c.finalTallyChecksum();
        e.finalizedAt = c.finalizedAt();
        e.reviewClearedTallyVersion = c.reviewClearedTallyVersion();
        e.updatedAt = c.updatedAt();

        Map<UUID, CandidateJpaEntity> existing = new HashMap<>();
        e.candidates.forEach(x -> existing.put(x.candidateId, x));
        for (Candidate d : c.candidates()) {
            CandidateJpaEntity x = existing.get(d.id());
            if (x == null) {
                e.candidates.add(new CandidateJpaEntity(d.id(), e, d.name(), d.status(), d.position()));
            } else {
                x.status = d.status();
            }
        }
    }
}
