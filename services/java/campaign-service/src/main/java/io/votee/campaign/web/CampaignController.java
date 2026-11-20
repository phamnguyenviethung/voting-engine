package io.votee.campaign.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.campaign.app.CampaignService;
import io.votee.campaign.app.CampaignService.CreateCampaign;
import io.votee.campaign.app.CampaignService.TransitionView;
import io.votee.campaign.domain.Campaign;
import io.votee.campaign.domain.Rules;

/**
 * Admin API. Authentication is out of scope; X-Admin-Id identifies the actor in the audit trail.
 */
@RestController
@RequestMapping("/v1/campaigns")
class CampaignController {
    private final CampaignService service;

    CampaignController(CampaignService service) {
        this.service = service;
    }

    record CreateRequest(@NotBlank String name, @NotNull Instant startsAt, @NotNull Instant endsAt,
                         @NotBlank String timezone, @NotNull Rules rules, List<String> candidates) {}

    record ReasonRequest(String reason) {
        String text() {
            return reason == null || reason.isBlank() ? "no reason given" : reason;
        }
    }

    record WindowRequest(@NotNull Instant startsAt, @NotNull Instant endsAt) {}

    record RulesRequest(@NotNull Rules rules) {}

    record CandidateRequest(@NotBlank String name) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CampaignView create(@Valid @RequestBody CreateRequest req, @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.create(
                new CreateCampaign(req.name(), req.startsAt(), req.endsAt(), req.timezone(), req.rules(), req.candidates()), admin));
    }

    @GetMapping("/{id}")
    CampaignView get(@PathVariable UUID id) {
        return CampaignView.of(service.get(id));
    }

    @GetMapping("/{id}/transitions")
    List<TransitionView> transitions(@PathVariable UUID id) {
        return service.transitions(id);
    }

    @PostMapping("/{id}/schedule")
    CampaignView schedule(@PathVariable UUID id, @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, Campaign::schedule));
    }

    @PostMapping("/{id}/pause")
    CampaignView pause(@PathVariable UUID id, @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, Campaign::pause));
    }

    @PostMapping("/{id}/resume")
    CampaignView resume(@PathVariable UUID id, @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, Campaign::resume));
    }

    @PostMapping("/{id}/end")
    CampaignView end(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest req,
                     @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        String reason = req == null ? "no reason given" : req.text();
        return CampaignView.of(service.command(id, admin, (c, now) -> c.endEarly(now, reason)));
    }

    @PostMapping("/{id}/cancel")
    CampaignView cancel(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest req,
                        @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        String reason = req == null ? "no reason given" : req.text();
        return CampaignView.of(service.command(id, admin, (c, now) -> c.cancel(now, reason)));
    }

    @PutMapping("/{id}/window")
    CampaignView window(@PathVariable UUID id, @Valid @RequestBody WindowRequest req,
                        @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, (c, now) -> {
            c.reschedule(req.startsAt(), req.endsAt(), now);
            return null;
        }));
    }

    @PutMapping("/{id}/rules")
    CampaignView rules(@PathVariable UUID id, @Valid @RequestBody RulesRequest req,
                       @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, (c, now) -> {
            c.replaceRules(req.rules(), now);
            return null;
        }));
    }

    @PostMapping("/{id}/candidates")
    @ResponseStatus(HttpStatus.CREATED)
    CampaignView addCandidate(@PathVariable UUID id, @Valid @RequestBody CandidateRequest req,
                              @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, (c, now) -> {
            c.addCandidate(req.name(), now);
            return null;
        }));
    }

    @PostMapping("/{id}/candidates/{candidateId}/withdraw")
    CampaignView withdraw(@PathVariable UUID id, @PathVariable UUID candidateId,
                          @RequestHeader(value = "X-Admin-Id", defaultValue = "admin") String admin) {
        return CampaignView.of(service.command(id, admin, (c, now) -> {
            c.withdrawCandidate(candidateId, now);
            return null;
        }));
    }
}
