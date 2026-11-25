package io.votee.identity.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import io.votee.identity.application.port.OpaqueTokens;
import io.votee.identity.domain.exception.InvalidVerificationCodeException;
import io.votee.identity.domain.exception.VerificationRateLimitedException;
import io.votee.identity.domain.model.Account;
import io.votee.identity.domain.model.VerificationChallenge;
import io.votee.identity.domain.model.VerificationChannel;
import io.votee.identity.domain.repository.VerificationChallengeRepository;
import io.votee.identity.domain.repository.VerificationSendRepository;
import io.votee.platform.Uuid7;

/**
 * Issues and checks one-time codes for both channels. Used inside the callers' transactions: a send that
 * hits a limit throws, which rolls back the counters it already claimed; a wrong guess throws too, and the
 * callers keep the claimed attempt by not rolling back for {@link InvalidVerificationCodeException}.
 */
public class VerificationCodes {
    private static final String WRONG = "the code is wrong or no longer valid; request a new one";

    private final VerificationChallengeRepository challenges;
    private final VerificationSendRepository sends;
    private final OpaqueTokens opaque;
    private final VerificationPolicy policy;

    public VerificationCodes(VerificationChallengeRepository challenges, VerificationSendRepository sends, OpaqueTokens opaque,
                             VerificationPolicy policy) {
        this.challenges = challenges;
        this.sends = sends;
        this.opaque = opaque;
        this.policy = policy;
    }

    public Duration validity() {
        return policy.codeTtl();
    }

    /**
     * Creates a challenge for {@code target} and returns the code to deliver. The caller must hold the account's
     * row lock (or have just inserted it), which makes the cooldown exact.
     */
    public String issue(Account account, VerificationChannel channel, String target, Instant now) {
        var last = challenges.lastSentAt(account.id(), channel);
        if (last.isPresent() && last.get().plus(policy.resendCooldown()).isAfter(now)) {
            throw new VerificationRateLimitedException("a code was sent moments ago; wait before asking again",
                    Duration.between(now, last.get().plus(policy.resendCooldown())));
        }
        LocalDate day = LocalDate.ofInstant(now, policy.zone());
        Duration untilTomorrow = Duration.between(now, day.plusDays(1).atStartOfDay(policy.zone()).toInstant());
        if (!sends.claim("ACCOUNT:" + account.id() + ":" + channel, day, policy.perAccountDaily())
                || !sends.claim("TARGET:" + channel + ":" + target, day, policy.perTargetDaily())) {
            throw new VerificationRateLimitedException("too many codes were requested today", untilTomorrow);
        }
        if (channel == VerificationChannel.PHONE && !sends.claim("BUDGET:PHONE", day, policy.smsDailyBudget())) {
            throw new VerificationRateLimitedException("text messages are unavailable for today", untilTomorrow);
        }
        String code = opaque.newVerificationCode();
        UUID id = Uuid7.next();
        challenges.insert(new VerificationChallenge(id, account.id(), channel, target, hash(id, code),
                now.plus(policy.codeTtl()), null), now);
        return code;
    }

    /** Uses the newest challenge of the account on the channel if {@code code} answers it; returns that challenge. */
    public VerificationChallenge check(UUID accountId, VerificationChannel channel, String code, Instant now) {
        VerificationChallenge latest = challenges.findLatest(accountId, channel)
                .orElseThrow(() -> new InvalidVerificationCodeException(WRONG));
        if (latest.consumed() || !challenges.claimAttempt(latest.id(), policy.maxAttempts(), now)) {
            throw new InvalidVerificationCodeException(WRONG);
        }
        boolean matches = MessageDigest.isEqual(latest.codeHash().getBytes(StandardCharsets.UTF_8),
                hash(latest.id(), code == null ? "" : code.trim()).getBytes(StandardCharsets.UTF_8));
        if (!matches || !challenges.consume(latest.id(), now)) throw new InvalidVerificationCodeException(WRONG);
        return latest;
    }

    /** The challenge id salts the hash, so equal codes of different challenges never share a hash. */
    private String hash(UUID challengeId, String code) {
        return opaque.hash(challengeId + ":" + code);
    }
}
