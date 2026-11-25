package io.votee.identity.domain.model;

/**
 * Roles carried as a token claim. ADMIN runs campaigns; AUDITOR may read campaigns, transitions, tally versions and
 * invalidations but change nothing.
 */
public enum Role { ADMIN, AUDITOR }
