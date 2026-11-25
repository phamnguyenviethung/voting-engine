-- Public listing (GET /v1/public/campaigns): newest start first, keyset-paged by (starts_at, campaign_id).
-- Drafts and cancelled campaigns are never listed, so they are not indexed.
CREATE INDEX campaign_public_idx ON campaign (starts_at DESC, campaign_id DESC)
    WHERE status NOT IN ('DRAFT', 'CANCELLED');
