-- One database, one schema per bounded context. Each service connects with its own role and
-- owns only its schema (see docs/adr/0001-system-decomposition.md).
-- Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE voting_service        LOGIN PASSWORD 'voting_service';
CREATE ROLE campaign_service LOGIN PASSWORD 'campaign_service';
CREATE ROLE credit_service   LOGIN PASSWORD 'credit_service';
CREATE ROLE identity_service LOGIN PASSWORD 'identity_service';
CREATE ROLE payment_service  LOGIN PASSWORD 'payment_service';

CREATE SCHEMA voting   AUTHORIZATION voting_service;
CREATE SCHEMA ranking  AUTHORIZATION voting_service;
CREATE SCHEMA integrity AUTHORIZATION voting_service;  -- fraud review (ADR-0017)
CREATE SCHEMA campaign AUTHORIZATION campaign_service;
CREATE SCHEMA credit   AUTHORIZATION credit_service;
CREATE SCHEMA identity AUTHORIZATION identity_service;
CREATE SCHEMA payment  AUTHORIZATION payment_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE voting_service        SET search_path = voting, ranking, integrity;
ALTER ROLE campaign_service SET search_path = campaign;
ALTER ROLE credit_service   SET search_path = credit;
ALTER ROLE identity_service SET search_path = identity;
ALTER ROLE payment_service  SET search_path = payment;
