-- Certification also needs Voting Core's clearance: the integrity review of a final tally version is complete.
ALTER TABLE campaign ADD COLUMN review_cleared_tally_version integer;
