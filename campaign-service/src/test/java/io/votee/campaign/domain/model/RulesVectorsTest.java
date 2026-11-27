package io.votee.campaign.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The vectors in contracts/rules are shared with voting-service, whose Rules.Validate must flag the same fields. A rule
 * set that this side accepts and Voting Core rejects would make campaign-service publish a snapshot that is refused
 * downstream.
 */
class RulesVectorsTest {

    @Test
    void flagsExactlyTheFieldsOfTheSharedVectors() throws Exception {
        JsonNode vectors = new ObjectMapper().readTree(Files.readString(Path.of("../contracts/rules/rules-validation.json")))
                .path("vectors");
        assertThat(vectors.size()).isPositive();

        List<String> failures = new ArrayList<>();
        for (JsonNode vector : vectors) {
            var flagged = new TreeSet<String>();
            for (String violation : toRules(vector.path("rules")).violations()) {
                flagged.add(violation.split(" ")[0]);
            }
            var expected = new TreeSet<String>();
            vector.path("invalid_fields").forEach(f -> expected.add(f.asString()));
            if (!flagged.equals(expected)) {
                failures.add(vector.path("name").asString() + ": flagged " + flagged + ", expected " + expected);
            }
        }
        assertThat(failures).isEmpty();
    }

    private static Rules toRules(JsonNode r) {
        return new Rules(
                r.path("free_votes_per_period").asInt(0),
                optionalInt(r, "free_votes_per_candidate_per_period"),
                r.has("quota_period") ? QuotaPeriod.valueOf(r.path("quota_period").asString()) : null,
                r.path("max_votes_per_request").asInt(0),
                r.path("free_vote_points").asInt(0),
                r.path("paid_vote_price").asInt(0),
                r.path("paid_vote_points").asInt(0),
                optionalInt(r, "paid_votes_per_period"),
                r.has("min_identity") ? MinIdentity.valueOf(r.path("min_identity").asString()) : null,
                r.path("min_account_age_seconds").asInt(0),
                r.path("ranking_freeze_seconds").asInt(0),
                r.path("review_period_seconds").asInt(0),
                r.path("otp_max_age_seconds").asInt(0));
    }

    private static Integer optionalInt(JsonNode r, String field) {
        return r.has(field) ? r.path(field).asInt() : null;
    }
}
