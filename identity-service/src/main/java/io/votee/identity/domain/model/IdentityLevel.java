package io.votee.identity.domain.model;

/** How well an account is known. A guest is not an account and never has a stored level. */
public enum IdentityLevel { GUEST, ACCOUNT, VERIFIED_ACCOUNT }
