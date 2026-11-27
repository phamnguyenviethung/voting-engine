-- Guest voting was removed; all campaigns require at least an ACCOUNT identity.
UPDATE campaign SET min_identity = 'ACCOUNT' WHERE min_identity = 'GUEST';

ALTER TABLE campaign DROP CONSTRAINT IF EXISTS campaign_paid_requires_account;
ALTER TABLE campaign DROP CONSTRAINT IF EXISTS campaign_account_age_requires_account;
ALTER TABLE campaign DROP CONSTRAINT IF EXISTS campaign_min_identity_check;

ALTER TABLE campaign ALTER COLUMN min_identity SET DEFAULT 'ACCOUNT';
ALTER TABLE campaign ADD CONSTRAINT campaign_min_identity_check
    CHECK (min_identity IN ('ACCOUNT', 'VERIFIED_ACCOUNT'));
