package io.votee.identity.infrastructure.persistence;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.votee.identity.application.port.Clock;
import io.votee.identity.domain.repository.AuthChallengeRepository;
import io.votee.identity.domain.repository.OidcAuthStateRepository;

/** Periodically removes long-expired auth challenges and OIDC auth states so short-lived tables stay bounded. */
@Component
class AuthStateCleanup {
    private static final Logger log = LoggerFactory.getLogger(AuthStateCleanup.class);
    private static final Duration RETENTION = Duration.ofHours(24);

    private final AuthChallengeRepository challenges;
    private final OidcAuthStateRepository oidcStates;
    private final Clock clock;

    AuthStateCleanup(AuthChallengeRepository challenges, OidcAuthStateRepository oidcStates, Clock clock) {
        this.challenges = challenges;
        this.oidcStates = oidcStates;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${votee.identity.cleanup-interval:1h}",
            initialDelayString = "${votee.identity.cleanup-interval:1h}")
    void cleanExpired() {
        try {
            var cutoff = clock.now().minus(RETENTION);
            int deletedChallenges = challenges.deleteExpiredBefore(cutoff);
            int deletedOidc = oidcStates.deleteExpiredBefore(cutoff);
            if (deletedChallenges > 0 || deletedOidc > 0) {
                log.debug("cleaned {} expired auth_challenge and {} oidc_auth_state rows", deletedChallenges, deletedOidc);
            }
        } catch (RuntimeException e) {
            log.warn("auth state cleanup failed; will retry on next schedule", e);
        }
    }
}
