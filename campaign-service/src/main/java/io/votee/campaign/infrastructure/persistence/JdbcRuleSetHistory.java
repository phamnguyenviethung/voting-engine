package io.votee.campaign.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.votee.campaign.application.port.RuleSetHistory;
import io.votee.campaign.domain.model.Rules;
import tools.jackson.databind.ObjectMapper;

/** {@code rule_set_history}: the rule set as JSON (snake_case, same shape as the snapshot event). */
@Repository
class JdbcRuleSetHistory implements RuleSetHistory {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    JdbcRuleSetHistory(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void record(UUID campaignId, int ruleSetVersion, Rules rules, Instant at) {
        jdbc.sql("""
                INSERT INTO rule_set_history (campaign_id, rule_set_version, rules, created_at)
                VALUES (:id, :version, CAST(:rules AS jsonb), :at)
                """)
                .param("id", campaignId)
                .param("version", ruleSetVersion)
                .param("rules", mapper.writeValueAsString(rules))
                .param("at", Timestamp.from(at))
                .update();
    }
}
