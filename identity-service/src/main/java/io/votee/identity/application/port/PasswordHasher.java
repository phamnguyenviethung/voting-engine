package io.votee.identity.application.port;

import io.votee.identity.domain.model.RawPassword;

public interface PasswordHasher {
    String hash(RawPassword password);

    /** Constant-cost check; must also spend the hashing time when {@code hash} is null (unknown email). */
    boolean matches(String rawPassword, String hash);
}
