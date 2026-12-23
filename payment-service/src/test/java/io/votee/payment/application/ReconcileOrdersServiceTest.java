package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderKind;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.domain.repository.OrderRepository;

class ReconcileOrdersServiceTest {
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    final OrderRepository orders = mock(OrderRepository.class);
    final ProviderEventService events = mock(ProviderEventService.class);
    final PaymentProvider fake = mock(PaymentProvider.class);
    final PaymentProvider sepay = mock(PaymentProvider.class);
    final ReconcileOrdersService service;

    ReconcileOrdersServiceTest() {
        when(fake.name()).thenReturn("fake");
        when(sepay.name()).thenReturn("sepay");
        service = new ReconcileOrdersService(orders, new PaymentProviders(List.of(fake, sepay), "fake"), events, () -> NOW,
                Duration.ofMinutes(15), Duration.ofHours(24));
    }

    static Order order(String provider) {
        return new Order(UUID.randomUUID(), "acc", UUID.randomUUID(), UUID.randomUUID(), OrderKind.PURCHASE, provider, "hosted_checkout",
                99000, "VND", 1000, OrderState.PENDING, null, null, 0, NOW.minus(Duration.ofHours(1)));
    }

    @Test
    void eachOrderIsAskedAboutAtItsOwnProviderAndAppliedUnderThatName() {
        var a = order("fake");
        var b = order("sepay");
        when(orders.claimPendingForReconciliation(any(), eq(List.of("fake", "sepay")), eq(ReconcileOrdersService.BATCH), eq(NOW))).thenReturn(List.of(a, b));
        when(fake.status(a.id())).thenReturn(Optional.of(new PaymentProvider.ChargeStatus(ProviderEventType.SUCCEEDED, null)));
        when(sepay.status(b.id())).thenReturn(Optional.empty());
        when(events.handle(eq("fake"), any(ProviderEvent.class))).thenReturn(ProviderEventService.Outcome.APPLIED);

        var report = service.run();

        assertThat(report.applied()).isEqualTo(1);
        verify(fake).status(a.id());
        verify(sepay).status(b.id());
        verify(fake, never()).status(b.id());
        verify(sepay, never()).status(a.id());
        verify(events).handle(eq("fake"), any(ProviderEvent.class));
        verify(events, never()).handle(eq("sepay"), any(ProviderEvent.class));
    }

    @Test
    void anOrderThatFailsToReconcileDoesNotStopTheOthers() {
        var a = order("sepay");
        var b = order("fake");
        when(orders.claimPendingForReconciliation(any(), any(), eq(ReconcileOrdersService.BATCH), eq(NOW))).thenReturn(List.of(a, b));
        when(sepay.status(a.id())).thenThrow(new IllegalStateException("provider down"));
        when(fake.status(b.id())).thenReturn(Optional.of(new PaymentProvider.ChargeStatus(ProviderEventType.SUCCEEDED, null)));
        when(events.handle(eq("fake"), any(ProviderEvent.class))).thenReturn(ProviderEventService.Outcome.APPLIED);

        assertThat(service.run().applied()).isEqualTo(1);
    }

    @Test
    void theAmountTheProviderReportsIsCheckedLikeAWebhooks() {
        var a = order("sepay");
        when(orders.claimPendingForReconciliation(any(), any(), eq(ReconcileOrdersService.BATCH), eq(NOW))).thenReturn(List.of(a));
        when(sepay.status(a.id())).thenReturn(Optional.of(new PaymentProvider.ChargeStatus(ProviderEventType.SUCCEEDED, 1000L)));
        when(events.handle(any(), any())).thenReturn(ProviderEventService.Outcome.AMOUNT_MISMATCH);

        assertThat(service.run().applied()).isZero();

        verify(events).handle("sepay", new ProviderEvent("reconcile:" + a.id() + ":SUCCEEDED", ProviderEventType.SUCCEEDED, a.id(), 1000L, NOW));
    }
}
