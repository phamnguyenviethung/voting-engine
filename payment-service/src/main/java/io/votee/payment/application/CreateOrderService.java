package io.votee.payment.application;

import java.util.List;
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
 * chargeback debt is open for the account and campaign; a settlement order pays that debt off.
 */
public class CreateOrderService {
    private final OrderRepository orders;
    private final DebtRepository debts;
    private final PackageCatalog catalog;
    private final PaymentProvider provider;
    private final Clock clock;

    public CreateOrderService(OrderRepository orders, DebtRepository debts, PackageCatalog catalog,
                              PaymentProvider provider, Clock clock) {
        this.orders = orders;
        this.debts = debts;
        this.catalog = catalog;
        this.provider = provider;
        this.clock = clock;
    }

    @Transactional
    public Order purchase(String accountId, UUID campaignId, UUID packageId) {
        if (campaignId == null || packageId == null) throw new InvalidInputException("campaign_id and package_id are required");
        debts.findOpen(accountId, campaignId).ifPresent(d -> {
            throw new PurchaseBlockedException(d.id(), d.amount(), d.currency());
        });
        PackageOffer offer = catalog.find(campaignId, packageId)
                .orElseThrow(() -> new PackageNotFoundException("vote package " + packageId + " does not exist in campaign " + campaignId));
        if (!offer.campaignOpen()) throw new CampaignClosedException("the campaign no longer sells packages");
        if (!offer.active()) throw new PackageUnavailableException("this vote package is not on sale");

        Order order = Order.purchase(Uuid7.next(), accountId, offer, clock.now());
        return create(order);
    }

    /** Idempotent: a settlement that is still waiting for payment is returned instead of a second one. */
    @Transactional
    public Order settleDebt(String accountId, UUID debtId) {
        Debt debt = debts.find(debtId).filter(d -> d.accountId().equals(accountId))
                .orElseThrow(() -> new DebtNotFoundException("debt " + debtId + " does not exist"));
        if (debt.state() != DebtState.OPEN) throw new InvalidInputException("this debt is already settled");
        return orders.findPendingSettlement(debtId).orElseGet(() -> create(Order.settlement(Uuid7.next(), debt, clock.now())));
    }

    private Order create(Order order) {
        orders.insert(order, clock.now());
        String url = provider.checkoutUrl(order);
        orders.setCheckoutUrl(order.id(), url, clock.now());
        return orders.find(order.id()).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<Debt> debts(String accountId) {
        return debts.listByAccount(accountId);
    }
}
