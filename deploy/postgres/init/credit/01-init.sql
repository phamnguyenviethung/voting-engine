-- Credit bounded context database. Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE credit_service LOGIN PASSWORD 'credit_service';
CREATE SCHEMA credit AUTHORIZATION credit_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE credit_service SET search_path = credit;
