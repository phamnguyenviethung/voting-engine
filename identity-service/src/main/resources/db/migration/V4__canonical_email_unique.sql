-- V3 filled email_canonical. From now on the canonical mailbox, not the typed address, is unique.
ALTER TABLE account ALTER COLUMN email_canonical SET NOT NULL;
ALTER TABLE account ADD CONSTRAINT account_email_canonical_key UNIQUE (email_canonical);
ALTER TABLE account DROP CONSTRAINT account_email_key;
