-- Review before the result becomes official (ADR-0017). A campaign with review_period_seconds > 0 stays FINALIZED,
-- with a provisional result, that long after its first final tally; the scheduler then moves it to CERTIFIED.
ALTER TABLE campaign
    ADD COLUMN review_period_seconds integer NOT NULL DEFAULT 0 CHECK (review_period_seconds BETWEEN 0 AND 2592000),
    ADD COLUMN finalized_at          timestamptz;

-- Campaigns finalized before this change: their FINALIZED transition is when the first tally arrived.
UPDATE campaign c SET finalized_at = t.occurred_at
  FROM (SELECT campaign_id, min(occurred_at) AS occurred_at FROM campaign_transition
         WHERE to_status = 'FINALIZED' GROUP BY campaign_id) t
 WHERE c.campaign_id = t.campaign_id AND c.status = 'FINALIZED';

ALTER TABLE campaign DROP CONSTRAINT campaign_status_check;
ALTER TABLE campaign ADD CONSTRAINT campaign_status_check CHECK (status IN (
    'DRAFT', 'SCHEDULED', 'ACTIVE', 'PAUSED', 'ENDED', 'FINALIZING', 'FINALIZED', 'CERTIFIED', 'CANCELLED'));

CREATE INDEX campaign_review_due_idx ON campaign (finalized_at) WHERE status = 'FINALIZED' AND review_period_seconds > 0;
