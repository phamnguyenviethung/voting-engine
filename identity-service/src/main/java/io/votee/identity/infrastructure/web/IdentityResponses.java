package io.votee.identity.infrastructure.web;

import java.util.List;
import java.util.UUID;

import io.votee.identity.application.TokenPair;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Role;
import io.votee.platform.auth.Caller;

/** JSON shapes of the identity API (snake_case via the global naming strategy). */
final class IdentityResponses {
    private IdentityResponses() {}

    record AccountResponse(UUID id, String email, String identityLevel, boolean emailVerified) {
        static AccountResponse of(Account a) {
            return new AccountResponse(a.id(), a.email().value(), a.level().name(), a.emailVerified());
        }
    }

    /** A code was sent (or, for the unauthenticated resend, may have been); {@code expiresIn} in seconds. */
    record CodeSentResponse(long expiresIn) {}

    record TokenResponse(String accessToken, String tokenType, long expiresIn, String refreshToken, String actorType,
                         String identityLevel) {
        static TokenResponse of(TokenPair p, long expiresIn) {
            return new TokenResponse(p.accessToken(), "Bearer", expiresIn, p.refreshToken(), p.actorType(), p.identityLevel());
        }
    }

    /** {@code phone} is masked: only its last three digits are shown. */
    record MeResponse(String subject, String actorType, String identityLevel, String email, List<String> roles,
                      Boolean emailVerified, String phone) {
        static MeResponse of(Account a) {
            return new MeResponse(a.subject(), "ACCOUNT", a.level().name(), a.email().value(),
                    a.roles().stream().map(Role::name).sorted().toList(), a.emailVerified(),
                    a.phone() == null ? null : a.phone().masked());
        }

        static MeResponse ofGuest(Caller c) {
            return new MeResponse(c.subject(), c.actorType(), c.level().name(), null, List.of(), null, null);
        }
    }
}
