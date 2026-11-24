package io.votee.campaign.infrastructure.web;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.campaign.application.VotePackageService;
import io.votee.campaign.domain.model.VotePackage;

/**
 * Vote packages. The admin endpoints under /v1 need the ADMIN role; the /internal endpoint is how
 * payment-service reads a package and must only be reachable from inside the deployment network.
 */
@RestController
class VotePackageController {
    private final VotePackageService packages;

    VotePackageController(VotePackageService packages) {
        this.packages = packages;
    }

    record PackageRequest(@NotBlank String name, long price, @NotBlank String currency, long credits, Boolean active) {}

    record PackageResponse(UUID packageId, UUID campaignId, String name, long price, String currency, long credits, boolean active) {
        static PackageResponse of(VotePackage p) {
            return new PackageResponse(p.packageId(), p.campaignId(), p.name(), p.price(), p.currency(), p.credits(), p.active());
        }
    }

    record CatalogResponse(UUID packageId, UUID campaignId, String name, long price, String currency, long credits,
                           boolean active, String campaignStatus) {}

    @PostMapping("/v1/campaigns/{campaignId}/packages")
    @ResponseStatus(HttpStatus.CREATED)
    PackageResponse create(@PathVariable UUID campaignId, @Valid @RequestBody PackageRequest req) {
        return PackageResponse.of(packages.create(campaignId, req.name(), req.price(), req.currency(), req.credits()));
    }

    @PutMapping("/v1/campaigns/{campaignId}/packages/{packageId}")
    PackageResponse update(@PathVariable UUID campaignId, @PathVariable UUID packageId, @Valid @RequestBody PackageRequest req) {
        return PackageResponse.of(packages.update(campaignId, packageId, req.name(), req.price(), req.currency(), req.credits(),
                req.active() == null || req.active()));
    }

    @GetMapping("/v1/campaigns/{campaignId}/packages")
    List<PackageResponse> list(@PathVariable UUID campaignId) {
        return packages.list(campaignId).stream().map(PackageResponse::of).toList();
    }

    @GetMapping("/internal/v1/campaigns/{campaignId}/packages")
    List<PackageResponse> listForCatalog(@PathVariable UUID campaignId) {
        return packages.list(campaignId).stream().map(PackageResponse::of).toList();
    }

    @GetMapping("/internal/v1/campaigns/{campaignId}/packages/{packageId}")
    CatalogResponse catalogEntry(@PathVariable UUID campaignId, @PathVariable UUID packageId) {
        var e = packages.entry(campaignId, packageId);
        VotePackage p = e.vote();
        return new CatalogResponse(p.packageId(), p.campaignId(), p.name(), p.price(), p.currency(), p.credits(), p.active(),
                e.campaignStatus().name());
    }
}
