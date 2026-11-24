-- Credit per campaign (ADR-0012): balances, reservations and ledger rows are keyed by
-- (account_id, campaign_id), and the ledger gains a REFUND entry type.
--
-- Existing rows have no campaign, and the ledger is append-only, so they cannot be attributed
-- or rewritten. The migration refuses to run on a database that holds credit data instead of
-- inventing a campaign for it. On a development database, reset the credit schema first.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM credit_account)
       OR EXISTS (SELECT 1 FROM credit_reservation)
       OR EXISTS (SELECT 1 FROM credit_ledger_entry) THEN
        RAISE EXCEPTION 'V2 credit-per-campaign: credit tables contain rows that have no campaign_id; '
                        'migrate or clear them explicitly before upgrading (see ADR-0012, open question 2)';
    END IF;
END
$$;

ALTER TABLE credit_account ADD COLUMN campaign_id uuid NOT NULL;
ALTER TABLE credit_account DROP CONSTRAINT credit_account_pkey;
ALTER TABLE credit_account ADD PRIMARY KEY (account_id, campaign_id);

ALTER TABLE credit_reservation ADD COLUMN campaign_id uuid NOT NULL;

ALTER TABLE credit_ledger_entry ADD COLUMN campaign_id uuid NOT NULL;
ALTER TABLE credit_ledger_entry DROP CONSTRAINT credit_ledger_entry_entry_type_check;
ALTER TABLE credit_ledger_entry ADD CONSTRAINT credit_ledger_entry_entry_type_check
    CHECK (entry_type IN ('GRANT', 'RESERVE', 'CAPTURE', 'RELEASE', 'REFUND'));

DROP INDEX credit_ledger_account_idx;
CREATE INDEX credit_ledger_balance_idx ON credit_ledger_entry (account_id, campaign_id, entry_id);
