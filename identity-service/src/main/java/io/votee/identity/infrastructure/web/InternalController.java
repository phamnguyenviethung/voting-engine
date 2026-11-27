package io.votee.identity.infrastructure.web;

import java.util.Set;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.votee.identity.application.AccountAccessService;
import io.votee.identity.application.SigningKeyService;
import io.votee.identity.domain.model.IdentityLevel;
import io.votee.identity.domain.model.Role;

/**
 * Operator API: key rotation and access changes (verification level, roles). /internal/** carries
 * no authentication and must only be reachable from inside the deployment network.
 */
@RestController
class InternalController {
    private final SigningKeyService keys;
    private final AccountAccessService access;

    InternalController(SigningKeyService keys, AccountAccessService access) {
        this.keys = keys;
        this.access = access;
    }

    record RotateResponse(String kid) {}

    record AccessRequest(@NotNull IdentityLevel identityLevel, Set<Role> roles, Boolean emailOtpRequired) {}

    @PostMapping("/internal/v1/keys/rotate")
    RotateResponse rotate() {
        return new RotateResponse(keys.rotate().kid());
    }

    @PutMapping("/internal/v1/accounts/{id}/access")
    IdentityResponses.MeResponse updateAccess(@PathVariable UUID id, @Valid @RequestBody AccessRequest req) {
        var updated = access.updateAccess(id, req.identityLevel(), req.roles(), req.emailOtpRequired());
        return IdentityResponses.MeResponse.of(updated, access.providersOf(updated.id()));
    }
}
