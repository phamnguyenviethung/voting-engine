package io.votee.campaign.domain.model;

/**
 * Access policy of a campaign: the weakest identity allowed to vote. A campaign with paid
 * votes never allows guests, so its default is ACCOUNT.
 */
public enum MinIdentity { GUEST, ACCOUNT, VERIFIED_ACCOUNT }
