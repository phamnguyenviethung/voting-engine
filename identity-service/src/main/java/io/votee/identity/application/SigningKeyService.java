package io.votee.identity.application;

import java.time.Instant;
import java.util.List;

import org.springframework.transaction.annotation.Transactional;

import io.votee.identity.application.port.Clock;
import io.votee.identity.application.port.KeyPairFactory;
import io.votee.identity.domain.model.SigningKey;
import io.votee.identity.domain.repository.SigningKeyRepository;

/**
 * Manages the signing keys. Rotation makes a new key active at once and keeps the old one
 * publishable for {@code keyOverlap}, which must cover the access-token lifetime plus the time
 * verifiers cache the JWKS, so no token signed before the rotation is rejected.
 */
public class SigningKeyService {
    private final SigningKeyRepository keys;
    private final KeyPairFactory factory;
    private final IdentityPolicy policy;
    private final Clock clock;

    public SigningKeyService(SigningKeyRepository keys, KeyPairFactory factory, IdentityPolicy policy, Clock clock) {
        this.keys = keys;
        this.factory = factory;
        this.policy = policy;
        this.clock = clock;
    }

    /** Makes sure a key can sign; instances starting together race on a unique index and one wins. */
    @Transactional
    public SigningKey ensureActive() {
        return keys.findActive().orElseGet(() -> {
            keys.insertActiveIfNone(factory.generate(clock.now()));
            return keys.findActive().orElseThrow();
        });
    }

    @Transactional
    public SigningKey rotate() {
        Instant now = clock.now();
        SigningKey next = factory.generate(now);
        keys.rotate(next, now.plus(policy.keyOverlap()), now);
        return next;
    }

    @Transactional(readOnly = true)
    public SigningKey active() {
        return keys.findActive().orElseThrow(() -> new IllegalStateException("no active signing key"));
    }

    /** Keys to publish in the JWKS: the active key and retired keys still inside their overlap window. */
    @Transactional(readOnly = true)
    public List<SigningKey> publishable() {
        return keys.findPublishable(clock.now());
    }
}
