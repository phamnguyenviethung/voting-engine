-- One database, one schema per bounded context. Each service connects with its own role and
-- owns only its schema (see docs/adr/0001-system-decomposition.md).
-- Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE vote_core        LOGIN PASSWORD 'vote_core';
CREATE ROLE campaign_service LOGIN PASSWORD 'campaign_service';
CREATE ROLE credit_service   LOGIN PASSWORD 'credit_service';

CREATE SCHEMA voting   AUTHORIZATION vote_core;
CREATE SCHEMA ranking  AUTHORIZATION vote_core;
CREATE SCHEMA campaign AUTHORIZATION campaign_service;
CREATE SCHEMA credit   AUTHORIZATION credit_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE vote_core        SET search_path = voting, ranking;
ALTER ROLE campaign_service SET search_path = campaign;
ALTER ROLE credit_service   SET search_path = credit;
