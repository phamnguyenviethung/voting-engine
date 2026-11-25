package io.votee.campaign.application;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.campaign.application.port.CampaignCatalog;
import io.votee.campaign.application.port.TransitionLog;
import io.votee.campaign.domain.exception.CampaignNotFoundException;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.model.Campaign;
import io.votee.campaign.domain.model.CampaignStatus;
import io.votee.campaign.domain.repository.CampaignRepository;

/** Read-side use cases. Never changes state. */
public class CampaignQueryService {
    public static final int MAX_PAGE = 200;

    private final CampaignRepository campaigns;
    private final TransitionLog transitions;
    private final CampaignCatalog catalog;

    public CampaignQueryService(CampaignRepository campaigns, TransitionLog transitions, CampaignCatalog catalog) {
        this.campaigns = campaigns;
        this.transitions = transitions;
        this.catalog = catalog;
    }

    @Transactional(readOnly = true)
    public Campaign get(UUID id) {
        return campaigns.findById(id).orElseThrow(() -> new CampaignNotFoundException(id));
    }

    /** The campaign as everyone may see it; a DRAFT or cancelled campaign does not exist for the public. */
    @Transactional(readOnly = true)
    public Campaign getPublic(UUID id) {
        Campaign campaign = get(id);
        if (!campaign.status().publiclyVisible()) throw new CampaignNotFoundException(id);
        return campaign;
    }

    /** One page of the public listing: {@code limit + 1} rows are read so the caller can tell whether another page follows. */
    @Transactional(readOnly = true)
    public List<CampaignCatalog.Summary> listPublic(Set<CampaignStatus> statuses, CampaignCatalog.After after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) throw new InvalidInputException("limit must be between 1 and " + MAX_PAGE);
        for (CampaignStatus s : statuses) {
            if (!s.publiclyVisible()) throw new InvalidInputException("status " + s + " is not public");
        }
        return catalog.list(statuses, after, limit + 1);
    }

    @Transactional(readOnly = true)
    public List<TransitionLog.Entry> transitions(UUID id) {
        get(id);
        return transitions.list(id);
    }
}
