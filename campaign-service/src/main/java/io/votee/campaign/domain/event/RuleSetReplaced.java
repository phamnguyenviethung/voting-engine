package io.votee.campaign.domain.event;

import java.util.UUID;

import io.votee.campaign.domain.model.Rules;

/** A new rule set version became active (also recorded for version 1 at creation). */
public record RuleSetReplaced(UUID campaignId, int ruleSetVersion, Rules rules) implements CampaignEvent {
}
