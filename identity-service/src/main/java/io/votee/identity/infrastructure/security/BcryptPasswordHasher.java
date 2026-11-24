package io.votee.identity.infrastructure.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.PasswordHasher;
import io.votee.identity.domain.model.RawPassword;

/** bcrypt, cost 12. */
@Component
class BcryptPasswordHasher implements PasswordHasher {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    /** A valid hash of a random password, compared against when the account does not exist. */
    private final String decoy = encoder.encode("decoy-" + System.nanoTime());

    @Override
    public String hash(RawPassword password) {
        return encoder.encode(password.value());
    }

    @Override
    public boolean matches(String rawPassword, String hash) {
        if (hash == null) {
            encoder.matches(rawPassword, decoy);
            return false;
        }
        return encoder.matches(rawPassword, hash);
    }
}
