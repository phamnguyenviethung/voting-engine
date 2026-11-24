package io.votee.campaign.domain.model;

/**
 * Access policy of a campaign (ADR-0010): the weakest identity allowed to vote. A campaign with paid
 * votes never allows guests, so its default is ACCOUNT.
 */
public enum MinIdentity { GUEST, ACCOUNT, VERIFIED_ACCOUNT }
