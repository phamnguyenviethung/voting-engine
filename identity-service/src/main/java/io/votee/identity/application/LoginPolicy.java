package io.votee.identity.application;

import java.time.Duration;

/** After {@code maxAttempts} logins without a success the account is locked for {@code lockDuration}. */
public record LoginPolicy(int maxAttempts, Duration lockDuration) {
}
