package io.votee.identity.domain.model;

/** Primary authentication factor that established a session or login challenge. */
public enum AuthMethod {
    PASSWORD("pwd"),
    GOOGLE_OIDC("google_oidc");

    private final String amr;

    AuthMethod(String amr) {
        this.amr = amr;
    }

    /** RFC 8176 / OIDC Authentication Methods Reference value placed in JWT {@code amr}. */
    public String amr() {
        return amr;
    }
}
