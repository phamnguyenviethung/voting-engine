package io.votee.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import io.votee.identity.domain.exception.EmailOtpRequiredException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.Role;

/**
 * Decides when an authentication attempt must complete an Email OTP challenge and how long step-up OTP proof
 * stays fresh for sensitive account actions.
 */
public record EmailOtpPolicy(Set<Role> requiredRoles, int afterFailedAttempts, Duration challengeTtl,
                             Duration stepUpMaxAge) {
    public EmailOtpPolicy {
        requiredRoles = requiredRoles == null ? Set.of() : Set.copyOf(requiredRoles);
    }

    public boolean isRequired(Account account, int priorFailedAttempts) {
        if (account.emailOtpRequired()) return true;
        if (!requiredRoles.isEmpty() && account.roles().stream().anyMatch(requiredRoles::contains)) return true;
        return afterFailedAttempts > 0 && priorFailedAttempts >= afterFailedAttempts;
    }

    public boolean hasFreshStepUp(Instant callerOtpVerifiedAt, Instant now) {
        return callerOtpVerifiedAt != null
                && !callerOtpVerifiedAt.plus(stepUpMaxAge).isBefore(now);
    }

    public void requireStepUp(Account account, Instant callerOtpVerifiedAt, Instant now) {
        if (!hasFreshStepUp(callerOtpVerifiedAt, now)) {
            throw EmailOtpRequiredException.forStepUp(account.email().masked());
        }
    }
}
