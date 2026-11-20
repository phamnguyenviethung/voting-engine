package io.votee.campaign.application;

import java.util.List;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.exception.CampaignNotFoundException;
import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.repository.CampaignRepository;

/** Read-side use cases. Never changes state. */
public class CampaignQueryService {
    private final CampaignRepository campaigns;
    private final TransitionLog transitions;

    public CampaignQueryService(CampaignRepository campaigns, TransitionLog transitions) {
        this.campaigns = campaigns;
        this.transitions = transitions;
    }

    @Transactional(readOnly = true)
    public Campaign get(UUID id) {
        return campaigns.findById(id).orElseThrow(() -> new CampaignNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public List<TransitionLog.Entry> transitions(UUID id) {
        get(id);
        return transitions.list(id);
    }
}
