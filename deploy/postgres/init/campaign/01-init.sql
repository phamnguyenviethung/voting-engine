-- Campaign bounded context database. Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE campaign_service LOGIN PASSWORD 'campaign_service';
CREATE SCHEMA campaign AUTHORIZATION campaign_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE campaign_service SET search_path = campaign;
