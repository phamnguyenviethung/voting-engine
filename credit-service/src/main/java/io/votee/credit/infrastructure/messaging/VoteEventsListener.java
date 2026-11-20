package io.votee.credit.infrastructure.messaging;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import io.votee.credit.application.SettleReservationService;
import io.votee.credit.domain.model.SettlementOutcome;
import io.votee.platform.events.EventEnvelope;
import io.votee.platform.events.EventReader;
import io.votee.platform.events.PoisonEventException;

/**
 * Inbound adapter: settles reservations from Voting Core events. VoteAccepted (paid) →
 * capture, CreditReleaseRequested → release. Both operations are idempotent, so at-least-once
 * delivery is safe.
 */
@Component
class VoteEventsListener {
    private static final Logger log = LoggerFactory.getLogger(VoteEventsListener.class);

    record VoteAccepted(UUID voteId, String voteType, UUID reservationId, UUID attemptId, Long creditAmount) {}

    record CreditReleaseRequested(UUID reservationKey, UUID reservationId, String accountId, String reason) {}

    private final EventReader reader;
    private final SettleReservationService settlements;

    VoteEventsListener(EventReader reader, SettleReservationService settlements) {
        this.reader = reader;
        this.settlements = settlements;
    }

    @KafkaListener(topics = "${votee.credit.vote-events-topic}", groupId = "votee-credit-service")
    void onVoteEvent(String value) {
        EventEnvelope env = reader.envelope(value);
        switch (env.eventType()) {
            case "voting.VoteAccepted" -> {
                VoteAccepted e = reader.payload(env, 1, VoteAccepted.class);
                if (!"PAID".equals(e.voteType())) return;
                if (e.reservationId() == null) throw new PoisonEventException("paid vote " + e.voteId() + " without reservation");
                var outcome = settlements.capture(e.reservationId(), "vote accepted: " + e.voteId());
                if (outcome == SettlementOutcome.NOT_FOUND) {
                    throw new PoisonEventException("unknown reservation " + e.reservationId());
                }
                log.debug("capture reservation={} outcome={}", e.reservationId(), outcome);
            }
            case "voting.CreditReleaseRequested" -> {
                CreditReleaseRequested e = reader.payload(env, 1, CreditReleaseRequested.class);
                if (e.reservationKey() == null) throw new PoisonEventException("release without reservation_key");
                // NOT_FOUND is normal: the attempt was abandoned before its reservation existed;
                // a late reservation is resolved by the expiry job.
                var outcome = settlements.releaseByKey(e.reservationKey(), "release requested: " + e.reason());
                log.debug("release key={} outcome={}", e.reservationKey(), outcome);
            }
            default -> {
                // other Voting Core events are not relevant here
            }
        }
    }
}
