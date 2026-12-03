package io.votee.payment.infrastructure.web;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.payment.application.CampaignProviderService;
import io.votee.payment.domain.exception.AdminRequiredException;
import io.votee.platform.auth.Caller;

/**
 * Which payment providers a campaign accepts. Administrators only; the token subject is recorded on every change. The
 * service itself admits any account, so the ADMIN role is checked here, as campaign-service does for its own endpoints.
 */
@RestController
class CampaignProviderController {
    private final CampaignProviderService providers;

    CampaignProviderController(CampaignProviderService providers) {
        this.providers = providers;
    }

    record SwitchRequest(@NotNull Boolean enabled) {}

    @GetMapping("/v1/campaigns/{campaignId}/payment-providers")
    List<PaymentResponses.CampaignProviderResponse> list(Caller caller, @PathVariable UUID campaignId) {
        requireAdmin(caller);
        return providers.list(campaignId).stream().map(PaymentResponses.CampaignProviderResponse::of).toList();
    }

    @PutMapping("/v1/campaigns/{campaignId}/payment-providers/{provider}")
    PaymentResponses.CampaignProviderResponse set(Caller caller, @PathVariable UUID campaignId, @PathVariable String provider,
                                                  @Valid @RequestBody SwitchRequest req) {
        requireAdmin(caller);
        return PaymentResponses.CampaignProviderResponse.of(providers.set(campaignId, provider, req.enabled(), caller.subject()));
    }

    /** Removes the campaign's own setting: it follows the deployment again. */
    @DeleteMapping("/v1/campaigns/{campaignId}/payment-providers/{provider}")
    @ResponseStatus(HttpStatus.OK)
    PaymentResponses.CampaignProviderResponse clear(Caller caller, @PathVariable UUID campaignId, @PathVariable String provider) {
        requireAdmin(caller);
        return PaymentResponses.CampaignProviderResponse.of(providers.clear(campaignId, provider));
    }

    private static void requireAdmin(Caller caller) {
        if (!caller.isAdmin()) throw new AdminRequiredException();
    }
}
