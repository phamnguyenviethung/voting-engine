package io.votee.campaign.infrastructure.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.model.Campaign;

record CampaignResponse(UUID campaignId, String name, String status, Instant startsAt, Instant endsAt, String timezone,
                        long snapshotVersion, int ruleSetVersion, RulesDto rules, List<CandidateResponse> candidates,
                        Integer finalTallyVersion, String finalTallyChecksum, Instant updatedAt) {

    record CandidateResponse(UUID candidateId, String name, String status, int position) {}

    record TransitionResponse(String fromStatus, String toStatus, String reason, String actor, Instant occurredAt) {
        static TransitionResponse of(TransitionLog.Entry e) {
            return new TransitionResponse(e.fromStatus() == null ? null : e.fromStatus().name(), e.toStatus().name(),
                    e.reason(), e.actor(), e.occurredAt());
        }
    }

    static CampaignResponse of(Campaign c) {
        return new CampaignResponse(c.id(), c.name(), c.status().name(), c.startsAt(), c.endsAt(), c.timezone(),
                c.snapshotVersion(), c.ruleSetVersion(), RulesDto.of(c.rules()),
                c.candidates().stream().map(x -> new CandidateResponse(x.id(), x.name(), x.status().name(), x.position())).toList(),
                c.finalTallyVersion(), c.finalTallyChecksum(), c.updatedAt());
    }
}
