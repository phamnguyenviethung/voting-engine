package io.votee.credit.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.votee.credit.domain.exception.InvalidInputException;

class ReservationTest {
    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final AccountId ACCOUNT = new AccountId("alice");
    static final CampaignId CAMPAIGN = new CampaignId(UUID.fromString("00000000-0000-0000-0000-00000000000a"));
    static final BalanceKey KEY = new BalanceKey(ACCOUNT, CAMPAIGN);

    static Reservation open(long amount) {
        return Reservation.open(UUID.randomUUID(), UUID.randomUUID(), KEY, new CreditAmount(amount),
                ReservationTtl.ofRequestedSeconds(600), NOW);
    }

    @Test
    void ttlDefaultsAndIsClamped() {
        assertThat(ReservationTtl.ofRequestedSeconds(0).value()).isEqualTo(Duration.ofSeconds(600));
        assertThat(ReservationTtl.ofRequestedSeconds(-5).value()).isEqualTo(Duration.ofSeconds(600));
        assertThat(ReservationTtl.ofRequestedSeconds(1).value()).isEqualTo(Duration.ofSeconds(30));
        assertThat(ReservationTtl.ofRequestedSeconds(100_000).value()).isEqualTo(Duration.ofSeconds(3600));
        assertThat(open(1).expiresAt()).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    void valueObjectsRejectInvalidInput() {
        assertThatThrownBy(() -> new AccountId("")).isInstanceOf(InvalidInputException.class);
        assertThatThrownBy(() -> new AccountId("x".repeat(129))).isInstanceOf(InvalidInputException.class);
        assertThat(AccountId.tryParse("x".repeat(129))).isEmpty();
        assertThatThrownBy(() -> new CreditAmount(0)).hasMessageContaining("positive");
        assertThatThrownBy(() -> new PaymentReference(" ")).hasMessageContaining("payment_reference");
        assertThatThrownBy(() -> new Reservation(UUID.randomUUID(), null, KEY, new CreditAmount(1),
                ReservationState.RESERVED, NOW)).hasMessageContaining("reservation_key");
    }

    @Test
    void retriesMustAskForTheSameThing() {
        Reservation r = open(300);
        assertThat(r.sameRequestAs(KEY, new CreditAmount(300))).isTrue();
        assertThat(r.sameRequestAs(KEY, new CreditAmount(301))).isFalse();
        assertThat(r.sameRequestAs(new BalanceKey(new AccountId("bob"), CAMPAIGN), new CreditAmount(300))).isFalse();
        assertThat(r.sameRequestAs(new BalanceKey(ACCOUNT, new CampaignId(UUID.randomUUID())), new CreditAmount(300))).isFalse();
    }

    /** Over a reservation's life the deltas move credit exactly once: reserved returns to 0. */
    @Test
    void ledgerDeltasBalance() {
        Reservation r = open(100);
        LedgerEntry reserve = r.reserveEntry();
        assertThat(reserve.availableDelta()).isEqualTo(-100);
        assertThat(reserve.reservedDelta()).isEqualTo(100);

        LedgerEntry capture = r.settlementEntry(ReservationState.CAPTURED);
        assertThat(reserve.reservedDelta() + capture.reservedDelta()).isZero();
        assertThat(reserve.availableDelta() + capture.availableDelta()).isEqualTo(-100);

        LedgerEntry release = r.settlementEntry(ReservationState.RELEASED);
        assertThat(reserve.reservedDelta() + release.reservedDelta()).isZero();
        assertThat(reserve.availableDelta() + release.availableDelta()).isZero();

        assertThat(capture.reference()).isEqualTo(r.reservationId().toString()).isEqualTo(release.reference());
        assertThatThrownBy(() -> r.settlementEntry(ReservationState.RESERVED)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void grantsAreIdentifiedByPaymentReference() {
        var payment = new PaymentReference("order-1");
        LedgerEntry g = LedgerEntry.grant(KEY, new CreditAmount(500), payment);
        assertThat(g.reference()).isEqualTo("payment:order-1");
        assertThat(g.sameGrantAs(LedgerEntry.grant(KEY, new CreditAmount(500), payment))).isTrue();
        assertThat(g.sameGrantAs(LedgerEntry.grant(KEY, new CreditAmount(999), payment))).isFalse();
        assertThat(g.sameGrantAs(LedgerEntry.grant(new BalanceKey(new AccountId("bob"), CAMPAIGN), new CreditAmount(500), payment))).isFalse();
        assertThat(g.sameGrantAs(LedgerEntry.grant(new BalanceKey(ACCOUNT, new CampaignId(UUID.randomUUID())), new CreditAmount(500), payment))).isFalse();
    }

    @Test
    void refundsTakeAvailableCreditOnlyAndAreIdentifiedByOrder() {
        var payment = new PaymentReference("order-1");
        LedgerEntry refund = LedgerEntry.refund(KEY, 120, payment);
        assertThat(refund.type()).isEqualTo(LedgerEntryType.REFUND);
        assertThat(refund.availableDelta()).isEqualTo(-120);
        assertThat(refund.reservedDelta()).isZero();
        assertThat(refund.reference()).isEqualTo("refund:order-1").isNotEqualTo(payment.ledgerReference());
        assertThat(LedgerEntry.refund(KEY, 0, payment).availableDelta()).isZero();
        assertThatThrownBy(() -> LedgerEntry.refund(KEY, -1, payment)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void campaignIdMustBeAUuid() {
        assertThatThrownBy(() -> new CampaignId(null)).isInstanceOf(InvalidInputException.class);
        assertThat(CampaignId.tryParse("not-a-uuid")).isEmpty();
        assertThat(CampaignId.tryParse(CAMPAIGN.toString())).contains(CAMPAIGN);
    }

    @Test
    void settlementOutcomeWhenNotReserved() {
        assertThat(SettlementOutcome.whenNotReserved(Optional.empty(), ReservationState.CAPTURED))
                .isEqualTo(SettlementOutcome.NOT_FOUND);
        assertThat(SettlementOutcome.whenNotReserved(Optional.of(ReservationState.CAPTURED), ReservationState.CAPTURED))
                .isEqualTo(SettlementOutcome.ALREADY_APPLIED);
        assertThat(SettlementOutcome.whenNotReserved(Optional.of(ReservationState.RELEASED), ReservationState.CAPTURED))
                .isEqualTo(SettlementOutcome.CONFLICT);
    }
}
