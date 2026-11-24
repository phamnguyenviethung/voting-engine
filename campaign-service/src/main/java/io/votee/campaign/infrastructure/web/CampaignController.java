package io.votee.campaign.infrastructure.web;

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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.votee.campaign.application.CampaignCommandService;
import io.votee.campaign.application.CampaignCommandService.CreateCampaign;
import io.votee.campaign.application.CampaignQueryService;
import io.votee.campaign.infrastructure.web.CampaignResponse.TransitionResponse;
import io.votee.platform.auth.Caller;

/**
 * Admin API (inbound adapter). Every request carries an access token with the ADMIN role (checked
 * by the shared auth filter); the verified token subject identifies the actor in the audit trail.
 */
@RestController
@RequestMapping("/v1/campaigns")
class CampaignController {
    private static final String NO_REASON = "no reason given";

    private final CampaignCommandService commands;
    private final CampaignQueryService queries;

    CampaignController(CampaignCommandService commands, CampaignQueryService queries) {
        this.commands = commands;
        this.queries = queries;
    }

    record CreateRequest(@NotBlank String name, @NotNull Instant startsAt, @NotNull Instant endsAt,
                         @NotBlank String timezone, @NotNull RulesDto rules, List<String> candidates) {}

    record ReasonRequest(String reason) {
        static String text(ReasonRequest req) {
            return req == null || req.reason() == null || req.reason().isBlank() ? NO_REASON : req.reason();
        }
    }

    record WindowRequest(@NotNull Instant startsAt, @NotNull Instant endsAt) {}

    record RulesRequest(@NotNull RulesDto rules) {}

    record CandidateRequest(@NotBlank String name) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CampaignResponse create(@Valid @RequestBody CreateRequest req, Caller caller) {
        return CampaignResponse.of(commands.create(new CreateCampaign(req.name(), req.startsAt(), req.endsAt(),
                req.timezone(), req.rules().toDomain(), req.candidates()), caller.subject()));
    }

    @GetMapping("/{id}")
    CampaignResponse get(@PathVariable UUID id) {
        return CampaignResponse.of(queries.get(id));
    }

    @GetMapping("/{id}/transitions")
    List<TransitionResponse> transitions(@PathVariable UUID id) {
        return queries.transitions(id).stream().map(TransitionResponse::of).toList();
    }

    @PostMapping("/{id}/schedule")
    CampaignResponse schedule(@PathVariable UUID id, Caller caller) {
        return CampaignResponse.of(commands.schedule(id, caller.subject()));
    }

    @PostMapping("/{id}/pause")
    CampaignResponse pause(@PathVariable UUID id, Caller caller) {
        return CampaignResponse.of(commands.pause(id, caller.subject()));
    }

    @PostMapping("/{id}/resume")
    CampaignResponse resume(@PathVariable UUID id, Caller caller) {
        return CampaignResponse.of(commands.resume(id, caller.subject()));
    }

    @PostMapping("/{id}/end")
    CampaignResponse end(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest req, Caller caller) {
        return CampaignResponse.of(commands.end(id, ReasonRequest.text(req), caller.subject()));
    }

    @PostMapping("/{id}/cancel")
    CampaignResponse cancel(@PathVariable UUID id, @RequestBody(required = false) ReasonRequest req, Caller caller) {
        return CampaignResponse.of(commands.cancel(id, ReasonRequest.text(req), caller.subject()));
    }

    @PutMapping("/{id}/window")
    CampaignResponse window(@PathVariable UUID id, @Valid @RequestBody WindowRequest req, Caller caller) {
        return CampaignResponse.of(commands.reschedule(id, req.startsAt(), req.endsAt(), caller.subject()));
    }

    @PutMapping("/{id}/rules")
    CampaignResponse rules(@PathVariable UUID id, @Valid @RequestBody RulesRequest req, Caller caller) {
        return CampaignResponse.of(commands.replaceRules(id, req.rules().toDomain(), caller.subject()));
    }

    @PostMapping("/{id}/candidates")
    @ResponseStatus(HttpStatus.CREATED)
    CampaignResponse addCandidate(@PathVariable UUID id, @Valid @RequestBody CandidateRequest req, Caller caller) {
        return CampaignResponse.of(commands.addCandidate(id, req.name(), caller.subject()));
    }

    @PostMapping("/{id}/candidates/{candidateId}/withdraw")
    CampaignResponse withdraw(@PathVariable UUID id, @PathVariable UUID candidateId, Caller caller) {
        return CampaignResponse.of(commands.withdrawCandidate(id, candidateId, caller.subject()));
    }
}
