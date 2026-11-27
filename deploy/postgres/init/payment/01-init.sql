-- Payment bounded context database. Development credentials only.

CREATE EXTENSION IF NOT EXISTS pg_stat_statements;

CREATE ROLE payment_service LOGIN PASSWORD 'payment_service';
CREATE SCHEMA payment AUTHORIZATION payment_service;

REVOKE ALL ON SCHEMA public FROM PUBLIC;

ALTER ROLE payment_service SET search_path = payment;
