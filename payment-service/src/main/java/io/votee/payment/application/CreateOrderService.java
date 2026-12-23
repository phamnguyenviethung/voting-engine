package io.votee.payment.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.transaction.annotation.Transactional;

import io.votee.payment.application.port.Clock;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.payment.domain.exception.CampaignClosedException;
import io.votee.payment.domain.exception.DebtNotFoundException;
import io.votee.payment.domain.exception.InvalidInputException;
import io.votee.payment.domain.exception.PackageNotFoundException;
import io.votee.payment.domain.exception.PackageUnavailableException;
import io.votee.payment.domain.exception.PurchaseBlockedException;
import io.votee.payment.domain.model.Debt;
import io.votee.payment.domain.model.DebtState;
import io.votee.payment.domain.model.Order;
import io.votee.payment.domain.model.PackageOffer;
import io.votee.payment.domain.repository.DebtRepository;
import io.votee.payment.domain.repository.OrderRepository;
import io.votee.platform.Uuid7;

/**
 * Creates orders. A purchase snapshots the package price at this moment and is refused while a
 * chargeback debt is open for the account and campaign; a settlement order pays that debt off. The provider and the
 * method come from {@link CampaignProviderService#choose}: what the buyer asked for, within what the campaign accepts.
 */
public class CreateOrderService {
    private final OrderRepository orders;
    private final DebtRepository debts;
    private final PackageCatalog catalog;
    private final CampaignProviderService campaignProviders;
    private final Clock clock;

    public CreateOrderService(OrderRepository orders, DebtRepository debts, PackageCatalog catalog,
                              CampaignProviderService campaignProviders, Clock clock) {
        this.orders = orders;
        this.debts = debts;
        this.catalog = catalog;
        this.campaignProviders = campaignProviders;
        this.clock = clock;
    }

    /**
     * Idempotent while unpaid: the same package on the same terms yields the order that is still waiting for payment, so
     * a double click cannot be paid twice. Not transactional: it calls campaign-service, and the order is one insert.
     */
    public Order purchase(String accountId, UUID campaignId, UUID packageId, String providerName, String method) {
        if (campaignId == null || packageId == null) throw new InvalidInputException("campaign_id and package_id are required");
        debts.findOpen(accountId, campaignId).ifPresent(d -> {
            throw new PurchaseBlockedException(d.id(), d.amount(), d.currency());
        });
        PackageOffer offer = catalog.find(campaignId, packageId)
                .orElseThrow(() -> new PackageNotFoundException("vote package " + packageId + " does not exist in campaign " + campaignId));
        if (!offer.campaignOpen()) throw new CampaignClosedException("the campaign does not sell packages in its current state");
        if (!offer.active()) throw new PackageUnavailableException("this vote package is not on sale");

        var choice = campaignProviders.choose(campaignId, offer.currency(), providerName, method);
        return create(Order.purchase(Uuid7.next(), accountId, offer, choice.provider().name(), choice.method(), clock.now()), choice.provider());
    }

    /** Idempotent: a settlement that is still waiting for payment is returned instead of a second one. */
    @Transactional
    public Order settleDebt(String accountId, UUID debtId, String providerName, String method) {
        Debt debt = debts.find(debtId).filter(d -> d.accountId().equals(accountId))
                .orElseThrow(() -> new DebtNotFoundException("debt " + debtId + " does not exist"));
        if (debt.state() != DebtState.OPEN) throw new InvalidInputException("this debt is already settled");
        return orders.findPendingSettlement(debtId).orElseGet(() -> {
            var choice = campaignProviders.choose(debt.campaignId(), debt.currency(), providerName, method);
            return create(Order.settlement(Uuid7.next(), debt, choice.provider().name(), choice.method(), clock.now()), choice.provider());
        });
    }

    private Order create(Order draft, PaymentProvider provider) {
        Order order = draft.withCheckout(provider.checkout(draft));
        while (!orders.insertIfNonePending(order, clock.now())) {
            Optional<Order> pending = orders.findPending(order.pendingKey());
            if (pending.isPresent()) return pending.get();
            // it stopped being PENDING in between, so there is room for this one now
        }
        return orders.find(order.id()).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<Debt> debts(String accountId) {
        return debts.listByAccount(accountId);
    }
}
