-- Identity bounded context database. Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE identity_service LOGIN PASSWORD 'identity_service';
CREATE SCHEMA identity AUTHORIZATION identity_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE identity_service SET search_path = identity;
