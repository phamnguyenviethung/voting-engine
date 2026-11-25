package io.votee.campaign.infrastructure.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.votee.campaign.application.CampaignQueryService;
import io.votee.campaign.application.port.CampaignCatalog;
import io.votee.campaign.domain.exception.InvalidInputException;
import io.votee.campaign.domain.model.CampaignStatus;
import tools.jackson.databind.ObjectMapper;

/**
 * What anyone may see of a campaign, without a token: a keyset-paged listing and the details a voter needs (window,
 * rules, candidates). A campaign still being prepared or cancelled does not exist here. No versions, checksums or
 * administrator ids.
 */
@RestController
@RequestMapping("/v1/public/campaigns")
class PublicCampaignController {
    private static final int DEFAULT_PAGE = 50;

    private final CampaignQueryService queries;
    private final ObjectMapper mapper;

    PublicCampaignController(CampaignQueryService queries, ObjectMapper mapper) {
        this.queries = queries;
        this.mapper = mapper;
    }

    record Cursor(Instant startsAt, UUID campaignId) {}

    record CampaignSummaryResponse(UUID campaignId, String name, String status, Instant startsAt, Instant endsAt, String timezone,
                                   int candidateCount, boolean paidVoting, String minIdentity) {
        static CampaignSummaryResponse of(CampaignCatalog.Summary s) {
            return new CampaignSummaryResponse(s.campaignId(), s.name(), s.status().name(), s.startsAt(), s.endsAt(),
                    s.timezone(), s.candidateCount(), s.paidVoting(), s.minIdentity().name());
        }
    }

    record CampaignPage(List<CampaignSummaryResponse> campaigns, String nextCursor) {}

    record CampaignDetailResponse(UUID campaignId, String name, String status, Instant startsAt, Instant endsAt, String timezone,
                                  RulesDto rules, List<CampaignResponse.CandidateResponse> candidates) {}

    /**
     * Newest start first. {@code status} may repeat to keep only some of the public statuses; {@code cursor} is the
     * {@code next_cursor} of the previous page.
     */
    @GetMapping
    CampaignPage list(@RequestParam(name = "status", required = false) List<String> status,
                      @RequestParam(name = "limit", defaultValue = "" + DEFAULT_PAGE) int limit,
                      @RequestParam(name = "cursor", required = false) String cursor) {
        List<CampaignCatalog.Summary> rows = queries.listPublic(statuses(status), decode(cursor), limit);
        boolean more = rows.size() > limit;
        List<CampaignCatalog.Summary> page = more ? rows.subList(0, limit) : rows;
        String next = more ? encode(page.get(page.size() - 1)) : null;
        return new CampaignPage(page.stream().map(CampaignSummaryResponse::of).toList(), next);
    }

    @GetMapping("/{id}")
    CampaignDetailResponse get(@PathVariable UUID id) {
        var c = queries.getPublic(id);
        return new CampaignDetailResponse(c.id(), c.name(), c.status().name(), c.startsAt(), c.endsAt(), c.timezone(),
                RulesDto.of(c.rules()),
                c.candidates().stream().map(x -> new CampaignResponse.CandidateResponse(x.id(), x.name(), x.status().name(), x.position())).toList());
    }

    private static Set<CampaignStatus> statuses(List<String> names) {
        Set<CampaignStatus> out = EnumSet.noneOf(CampaignStatus.class);
        if (names == null) return out;
        for (String n : names) {
            try {
                out.add(CampaignStatus.valueOf(n));
            } catch (IllegalArgumentException e) {
                throw new InvalidInputException("unknown status " + n);
            }
        }
        return out;
    }

    private String encode(CampaignCatalog.Summary last) {
        byte[] json = mapper.writeValueAsBytes(new Cursor(last.startsAt(), last.campaignId()));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
    }

    private CampaignCatalog.After decode(String cursor) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            Cursor c = mapper.readValue(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8), Cursor.class);
            if (c.startsAt() == null || c.campaignId() == null) throw new IllegalArgumentException("incomplete cursor");
            return new CampaignCatalog.After(c.startsAt(), c.campaignId());
        } catch (RuntimeException e) {
            throw new InvalidInputException("cursor is not valid");
        }
    }
}
