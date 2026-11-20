package io.votee.credit.infrastructure.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param voteEventsTopic   Voting Core events (VoteAccepted → capture, CreditReleaseRequested → release)
 * @param votingInternalUrl Voting Core internal API, asked about expired reservations
 * @param recheckDelay      wait before asking again about a still-pending reservation
 */
@ConfigurationProperties("votee.credit")
public record CreditProperties(String voteEventsTopic, String votingInternalUrl, Duration recheckDelay) {
    public CreditProperties {
        if (recheckDelay == null) recheckDelay = Duration.ofSeconds(30);
    }
}
