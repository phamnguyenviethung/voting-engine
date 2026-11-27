package io.votee.campaign.domain.model;

/**
 * Access policy of a campaign: the weakest identity allowed to vote. Defaults to ACCOUNT.
 */
public enum MinIdentity { ACCOUNT, VERIFIED_ACCOUNT }
