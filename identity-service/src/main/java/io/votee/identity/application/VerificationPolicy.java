package io.votee.identity.application;

import java.time.Duration;
import java.time.ZoneId;

/**
 * Multi-layered OTP anti-spam and brute-force limits. A code is short-lived and accepts few guesses; sends are
 * throttled by progressive exponential backoff per {@code (account, purpose)}, hourly burst limits per target,
 * daily caps per account/target, and global daily budgets per channel (email and SMS). Days and hours are
 * counted in {@code zone}.
 *
 * @param phoneQuarantine how long a released phone cannot be bound to another account
 */
public record VerificationPolicy(Duration codeTtl, int maxAttempts, Duration resendCooldown,
                                 int resendBackoffMultiplier, Duration resendMaxCooldown, Duration resendBackoffWindow,
                                 int perAccountDaily, int perTargetDaily, int perTargetHourly,
                                 int emailDailyBudget, int smsDailyBudget, int maxSendsPerChallenge,
                                 Duration phoneQuarantine, ZoneId zone) {

    /** Computes the required wait duration after {@code recentSends} codes in the backoff window. */
    public Duration cooldownFor(int recentSends) {
        if (recentSends <= 1 || resendBackoffMultiplier <= 1) return resendCooldown;
        long seconds = resendCooldown.toSeconds();
        long maxSeconds = Math.max(seconds, resendMaxCooldown.toSeconds());
        for (int i = 1; i < recentSends && seconds < maxSeconds; i++) {
            seconds = seconds > maxSeconds / resendBackoffMultiplier ? maxSeconds : seconds * resendBackoffMultiplier;
        }
        return Duration.ofSeconds(Math.min(seconds, maxSeconds));
    }
}
