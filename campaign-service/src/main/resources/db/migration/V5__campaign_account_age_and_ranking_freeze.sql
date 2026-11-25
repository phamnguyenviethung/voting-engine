-- Rules against last-minute account farms and for a suspenseful finish (ADR-0016).
-- min_account_age_seconds: how old an account must be to vote (0: no minimum; needs min_identity above GUEST).
-- ranking_freeze_seconds: the public live ranking stops changing this long before ends_at (0: never frozen).
ALTER TABLE campaign
    ADD COLUMN min_account_age_seconds integer NOT NULL DEFAULT 0 CHECK (min_account_age_seconds BETWEEN 0 AND 31536000),
    ADD COLUMN ranking_freeze_seconds  integer NOT NULL DEFAULT 0 CHECK (ranking_freeze_seconds BETWEEN 0 AND 2592000);

ALTER TABLE campaign ADD CONSTRAINT campaign_account_age_requires_account
    CHECK (min_account_age_seconds = 0 OR min_identity <> 'GUEST');
