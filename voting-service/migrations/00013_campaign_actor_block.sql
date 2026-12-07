-- +goose Up
-- Confirming an integrity review case also bars its actors from voting further in that campaign; without it they
-- could replace the invalidated votes with new ones that no later scan reports, as a decided case is never reopened.

CREATE TABLE voting.campaign_actor_block (
    campaign_id uuid        NOT NULL,
    actor_id    text        NOT NULL,
    reason      text        NOT NULL,
    blocked_at  timestamptz NOT NULL,
    PRIMARY KEY (campaign_id, actor_id)
);

CREATE TRIGGER campaign_actor_block_append_only BEFORE UPDATE OR DELETE ON voting.campaign_actor_block
    FOR EACH ROW EXECUTE FUNCTION voting.forbid_mutation();

-- Actors of cases confirmed before this change.
INSERT INTO voting.campaign_actor_block (campaign_id, actor_id, reason, blocked_at)
SELECT c.campaign_id, m.actor_id,
       format('integrity case %s (%s) confirmed by %s: %s', c.case_id, c.rule, c.decided_by, c.decision_reason),
       c.decided_at
  FROM integrity.review_case c JOIN integrity.review_case_member m ON m.case_id = c.case_id
 WHERE c.status = 'CONFIRMED'
 ORDER BY c.decided_at
    ON CONFLICT DO NOTHING;

-- +goose Down
DROP TABLE voting.campaign_actor_block;
