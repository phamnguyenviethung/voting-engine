package io.votee.platform.auth;

/** How well an actor is known. Ordered: a higher level satisfies a lower requirement. */
public enum IdentityLevel {
    ACCOUNT, VERIFIED_ACCOUNT;

    public boolean atLeast(IdentityLevel required) {
        return compareTo(required) >= 0;
    }
}
