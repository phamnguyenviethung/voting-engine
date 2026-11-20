package io.votee.campaign.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.votee.campaign.domain.Campaign;
import io.votee.campaign.domain.Rules;

record CampaignView(UUID campaignId, String name, String status, Instant startsAt, Instant endsAt, String timezone,
                    long snapshotVersion, int ruleSetVersion, Rules rules, List<CandidateView> candidates,
                    Integer finalTallyVersion, String finalTallyChecksum, Instant updatedAt) {

    record CandidateView(UUID candidateId, String name, String status, int position) {}

    static CampaignView of(Campaign c) {
        return new CampaignView(c.id(), c.name(), c.status().name(), c.startsAt(), c.endsAt(), c.timezone(),
                c.snapshotVersion(), c.ruleSetVersion(), c.rules(),
                c.candidates().stream().map(x -> new CandidateView(x.id(), x.name(), x.status().name(), x.position())).toList(),
                c.finalTallyVersion(), c.finalTallyChecksum(), c.updatedAt());
    }
}
