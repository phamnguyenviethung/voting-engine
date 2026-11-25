package io.votee.identity.application;

import java.time.Duration;
import java.time.ZoneId;

/**
 * Limits on verification codes. A code is short-lived and accepts few guesses; sends are limited per account
 * (with a cooldown), per target and, for text messages, by a daily budget, because every SMS costs money and
 * SMS pumping turns a send endpoint into a cost attack. Days are counted in {@code zone}.
 *
 * @param phoneQuarantine how long a released phone cannot be bound to another account
 */
public record VerificationPolicy(Duration codeTtl, int maxAttempts, Duration resendCooldown, int perAccountDaily,
                                 int perTargetDaily, int smsDailyBudget, Duration phoneQuarantine, ZoneId zone) {
}
