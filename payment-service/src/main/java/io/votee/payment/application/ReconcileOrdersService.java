package io.votee.payment.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.ProviderEvent;
import io.votee.payment.domain.model.ProviderEventType;
import io.votee.payment.domain.repository.OrderRepository;

/**
 * Catches up on orders whose webhook never arrived: PENDING orders older than {@code pendingAfter} are
 * compared with what their own provider reports, the amount included. The answer goes through the same path as a webhook, with a
 * synthetic event id, so it is idempotent and cannot disagree with a webhook that arrives later. An
 * order the provider knows nothing about for {@code abandonAfter} is marked FAILED (checkout abandoned).
 */
public class ReconcileOrdersService {
    private static final Logger log = LoggerFactory.getLogger(ReconcileOrdersService.class);
    static final int BATCH = 100;

    public record Report(int checked, int applied, int abandoned) {}

    private final OrderRepository orders;
    private final PaymentProviders providers;
    private final ProviderEventService events;
    private final Clock clock;
    private final Duration pendingAfter;
    private final Duration abandonAfter;

    public ReconcileOrdersService(OrderRepository orders, PaymentProviders providers, ProviderEventService events, Clock clock,
                                  Duration pendingAfter, Duration abandonAfter) {
        this.orders = orders;
        this.providers = providers;
        this.events = events;
        this.clock = clock;
        this.pendingAfter = pendingAfter;
        this.abandonAfter = abandonAfter;
    }

    /**
     * One pass. Deliberately not transactional: each order is settled in its own transaction by
     * {@link ProviderEventService}, which is idempotent, so several instances may reconcile at once.
     */
    public Report run() {
        Instant now = clock.now();
        // Only orders of a provider this deployment runs: orders of a provider that was removed must not fill the batch and starve the rest.
        List<String> running = providers.all().stream().map(PaymentProvider::name).toList();
        List<Order> due = orders.claimPendingForReconciliation(now.minus(pendingAfter), running, BATCH, now);
        int applied = 0;
        int abandoned = 0;
        for (Order order : due) {
            PaymentProvider provider = providers.get(order.provider());
            try {
                var status = provider.status(order.id());
                if (status.isPresent()) {
                    var outcome = events.handle(provider.name(), new ProviderEvent("reconcile:" + order.id() + ":" + status.get().type(),
                            status.get().type(), order.id(), status.get().amount(), now));
                    if (outcome == ProviderEventService.Outcome.APPLIED) applied++;
                } else if (order.createdAt().isBefore(now.minus(abandonAfter))) {
                    var outcome = events.handle(provider.name(), new ProviderEvent("reconcile:" + order.id() + ":" + ProviderEventType.FAILED,
                            ProviderEventType.FAILED, order.id(), null, now));
                    if (outcome == ProviderEventService.Outcome.APPLIED) abandoned++;
                }
            } catch (RuntimeException e) {
                log.warn("could not reconcile order {}; it stays pending", order.id(), e);
            }
        }
        return new Report(due.size(), applied, abandoned);
    }
}
