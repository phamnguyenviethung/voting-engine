package io.votee.payment.infrastructure.web;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.payment.application.CampaignProviderService;
import io.votee.payment.application.CreateOrderService;
import io.votee.payment.application.OrderQueryService;
import io.votee.payment.application.port.PackageCatalog;
import io.votee.payment.application.port.PaymentProvider;
import io.votee.platform.auth.Caller;

/**
 * The buyer's API. The shared auth filter requires an account-level token; the token subject is the
 * account id, so a buyer only ever sees their own orders.
 */
@RestController
class OrderController {
    private final CreateOrderService creation;
    private final OrderQueryService queries;
    private final PackageCatalog catalog;
    private final CampaignProviderService campaignProviders;

    OrderController(CreateOrderService creation, OrderQueryService queries, PackageCatalog catalog,
                    CampaignProviderService campaignProviders) {
        this.creation = creation;
        this.queries = queries;
        this.catalog = catalog;
        this.campaignProviders = campaignProviders;
    }

    /** {@code provider} and {@code method} are optional: left out, the campaign's default provider and its first method are used. */
    record CreateOrderRequest(@NotNull UUID campaignId, @NotNull UUID packageId, String provider, String method) {}

    /** How a debt is settled; the whole body is optional. */
    record SettlementRequest(String provider, String method) {}

    @PostMapping("/v1/orders")
    @ResponseStatus(HttpStatus.CREATED)
    PaymentResponses.OrderResponse create(Caller caller, @Valid @RequestBody CreateOrderRequest req) {
        return PaymentResponses.OrderResponse.of(creation.purchase(caller.subject(), req.campaignId(), req.packageId(), req.provider(), req.method()));
    }

    @GetMapping("/v1/orders/{orderId}")
    PaymentResponses.OrderResponse get(Caller caller, @PathVariable UUID orderId) {
        return PaymentResponses.OrderResponse.of(queries.get(caller.subject(), orderId));
    }

    @GetMapping("/v1/campaigns/{campaignId}/packages")
    List<PaymentResponses.PackageResponse> packages(@PathVariable UUID campaignId) {
        return catalog.listActive(campaignId).stream().map(PaymentResponses.PackageResponse::of).toList();
    }

    /** The providers (and their methods) this campaign accepts, optionally only those that charge in {@code currency}. */
    @GetMapping("/v1/campaigns/{campaignId}/payment-methods")
    PaymentResponses.PaymentMethodsResponse paymentMethods(@PathVariable UUID campaignId, @RequestParam(required = false) String currency) {
        List<PaymentProvider> open = campaignProviders.open(campaignId).stream()
                .filter(p -> currency == null || p.supportsCurrency(currency)).toList();
        String defaultProvider = campaignProviders.defaultProvider(campaignId);
        boolean defaultOffered = open.stream().anyMatch(p -> p.name().equals(defaultProvider));
        return new PaymentResponses.PaymentMethodsResponse(defaultOffered ? defaultProvider : null,
                open.stream().map(p -> new PaymentResponses.PaymentMethodResponse(p.name(), p.methods())).toList());
    }

    @GetMapping("/v1/accounts/me/debts")
    List<PaymentResponses.DebtResponse> debts(Caller caller) {
        return creation.debts(caller.subject()).stream().map(PaymentResponses.DebtResponse::of).toList();
    }

    @PostMapping("/v1/debts/{debtId}/settlement")
    @ResponseStatus(HttpStatus.CREATED)
    PaymentResponses.OrderResponse settle(Caller caller, @PathVariable UUID debtId, @RequestBody(required = false) SettlementRequest req) {
        return PaymentResponses.OrderResponse.of(req == null ? creation.settleDebt(caller.subject(), debtId, null, null)
                : creation.settleDebt(caller.subject(), debtId, req.provider(), req.method()));
    }
}
