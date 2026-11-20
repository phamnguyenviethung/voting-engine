package io.votee.campaign.application.port;

import java.time.Instant;
import java.util.UUID;

import io.votee.campaign.domain.model.Rules;

/** Every rule set version ever active, for audit. */
public interface RuleSetHistory {
    void record(UUID campaignId, int ruleSetVersion, Rules rules, Instant at);
}
