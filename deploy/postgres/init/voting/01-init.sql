-- Voting bounded context database (voting, ranking, integrity schemas).
-- Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE voting_service LOGIN PASSWORD 'voting_service';
-- The voting-worker processes connect as this role: same data access as voting_service, but a connection cap of its
-- own, so a heavy scan or rebuild cannot use up the connections the vote API needs.
CREATE ROLE voting_worker  LOGIN PASSWORD 'voting_worker' CONNECTION LIMIT 40;

CREATE SCHEMA voting    AUTHORIZATION voting_service;
CREATE SCHEMA ranking   AUTHORIZATION voting_service;
CREATE SCHEMA integrity AUTHORIZATION voting_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE voting_service SET search_path = voting, ranking, integrity;
ALTER ROLE voting_worker  SET search_path = voting, ranking, integrity;
GRANT USAGE ON SCHEMA voting, ranking, integrity TO voting_worker;
ALTER DEFAULT PRIVILEGES FOR ROLE voting_service IN SCHEMA voting, ranking, integrity
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO voting_worker;
ALTER DEFAULT PRIVILEGES FOR ROLE voting_service IN SCHEMA voting, ranking, integrity
    GRANT USAGE, SELECT ON SEQUENCES TO voting_worker;
