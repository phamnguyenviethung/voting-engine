package io.votee.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.PaymentEventPublisher;
import io.votee.payment.domain.exception.OrderNotFoundException;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.OrderKind;
import io.votee.payment.domain.model.OrderState;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.domain.repository.DebtRepository;
import io.votee.payment.domain.repository.OrderRepository;
import io.votee.payment.domain.repository.WebhookEventRepository;

class ProviderEventServiceTest {
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    final OrderRepository orders = mock(OrderRepository.class);
    final WebhookEventRepository webhooks = mock(WebhookEventRepository.class);
    final PaymentEventPublisher publisher = mock(PaymentEventPublisher.class);
    final ProviderEventService service = new ProviderEventService(orders, mock(DebtRepository.class), webhooks, publisher, () -> NOW);

    @BeforeEach
    void orderPricedAt99000() {
        var order = new Order(ORDER, "acc", UUID.randomUUID(), UUID.randomUUID(), OrderKind.PURCHASE, "sepay", "hosted_checkout", 99000, "VND", 1000,
                OrderState.PENDING, null, null, 0, NOW);
        when(orders.findForUpdate(ORDER)).thenReturn(Optional.of(order));
        when(webhooks.insertIfAbsent(anyString(), any(), any())).thenReturn(true);
    }

    @Test
    void aPaymentForAnotherAmountIsRecordedButConfirmsNothing() {
        var outcome = service.handle("sepay", new ProviderEvent("ORDER_PAID:1", ProviderEventType.SUCCEEDED, ORDER, 98000L, NOW));

        assertThat(outcome).isEqualTo(ProviderEventService.Outcome.AMOUNT_MISMATCH);
        verify(webhooks).insertIfAbsent(eq("sepay"), any(), eq(NOW));
        verify(orders, never()).updateState(any(), any(), any());
        verify(publisher, never()).paymentConfirmed(any(), any());
    }

    @Test
    void aPaymentForTheOrderAmountConfirmsIt() {
        var outcome = service.handle("sepay", new ProviderEvent("ORDER_PAID:1", ProviderEventType.SUCCEEDED, ORDER, 99000L, NOW));

        assertThat(outcome).isEqualTo(ProviderEventService.Outcome.APPLIED);
        verify(orders).updateState(ORDER, OrderState.PAID, NOW);
        verify(publisher).paymentConfirmed(any(), eq(NOW));
    }

    @Test
    void anEventWithoutAnAmountIsNotChecked() {
        var outcome = service.handle("sepay", new ProviderEvent("e-1", ProviderEventType.SUCCEEDED, ORDER, null, NOW));

        assertThat(outcome).isEqualTo(ProviderEventService.Outcome.APPLIED);
    }

    @Test
    void aProviderCannotConfirmAnOrderOfAnotherProvider() {
        assertThatThrownBy(() -> service.handle("fake", new ProviderEvent("e-1", ProviderEventType.SUCCEEDED, ORDER, null, NOW)))
                .isInstanceOf(OrderNotFoundException.class);

        verify(orders, never()).updateState(any(), any(), any());
        verify(publisher, never()).paymentConfirmed(any(), any());
    }
}
