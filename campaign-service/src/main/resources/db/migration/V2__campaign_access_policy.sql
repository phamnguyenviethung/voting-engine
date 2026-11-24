-- Access policy (ADR-0010): the weakest identity allowed to vote. A campaign with paid votes never
-- allows guests, so existing paid campaigns move to ACCOUNT.
ALTER TABLE campaign ADD COLUMN min_identity text NOT NULL DEFAULT 'GUEST'
    CHECK (min_identity IN ('GUEST', 'ACCOUNT', 'VERIFIED_ACCOUNT'));

UPDATE campaign SET min_identity = 'ACCOUNT' WHERE paid_vote_price > 0;

ALTER TABLE campaign ADD CONSTRAINT campaign_paid_requires_account CHECK (paid_vote_price = 0 OR min_identity <> 'GUEST');
