package io.votee.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

class VerificationPolicyTest {
    final VerificationPolicy policy = new VerificationPolicy(
            Duration.ofMinutes(10), 5, Duration.ofSeconds(60), 2, Duration.ofMinutes(15), Duration.ofHours(1),
            5, 5, 3, 50_000, 10_000, 3, Duration.ofDays(30), ZoneId.of("Asia/Ho_Chi_Minh"));

    @Test
    void cooldownBacksOffExponentiallyAndCapsAtMax() {
        assertThat(policy.cooldownFor(0)).isEqualTo(Duration.ofSeconds(60));
        assertThat(policy.cooldownFor(1)).isEqualTo(Duration.ofSeconds(60));
        assertThat(policy.cooldownFor(2)).isEqualTo(Duration.ofSeconds(120));
        assertThat(policy.cooldownFor(3)).isEqualTo(Duration.ofSeconds(240));
        assertThat(policy.cooldownFor(4)).isEqualTo(Duration.ofSeconds(480));
        assertThat(policy.cooldownFor(5)).isEqualTo(Duration.ofMinutes(15));
        assertThat(policy.cooldownFor(20)).isEqualTo(Duration.ofMinutes(15));
    }
}
