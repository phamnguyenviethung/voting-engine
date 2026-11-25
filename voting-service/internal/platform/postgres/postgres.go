// Package postgres provides connection pooling and schema migrations for voting-service.
package postgres

import (
	"context"
	"database/sql"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/jackc/pgx/v5/stdlib"
	"github.com/pressly/goose/v3"

	"github.com/votee/voting-service/migrations"
)

// TransactionTimeout bounds every transaction opened by voting-service. Campaign finalization
// waits longer than this after ends_at (closing barrier, ADR-0005). Requires PostgreSQL 17+.
const TransactionTimeout = "5s"

// NewPool opens a connection pool with session settings required by Voting Core, using
// TransactionTimeout.
func NewPool(ctx context.Context, databaseURL, applicationName string, maxConns int32) (*pgxpool.Pool, error) {
	return NewPoolWithTimeout(ctx, databaseURL, applicationName, maxConns, TransactionTimeout)
}

// NewPoolWithTimeout is NewPool with a custom transaction_timeout, for workers whose
// transactions legitimately span network calls (the outbox relay holds row locks while
// producing to Kafka). Vote transactions must always use TransactionTimeout.
func NewPoolWithTimeout(ctx context.Context, databaseURL, applicationName string, maxConns int32, txTimeout string) (*pgxpool.Pool, error) {
	cfg, err := pgxpool.ParseConfig(databaseURL)
	if err != nil {
		return nil, fmt.Errorf("parse database url: %w", err)
	}
	cfg.ConnConfig.RuntimeParams["application_name"] = applicationName
	cfg.ConnConfig.RuntimeParams["transaction_timeout"] = txTimeout
	if maxConns > 0 {
		cfg.MaxConns = maxConns
	}
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		return nil, fmt.Errorf("create pool: %w", err)
	}
	if err := pool.Ping(ctx); err != nil {
		pool.Close()
		return nil, fmt.Errorf("ping database: %w", err)
	}
	return pool, nil
}

// Migrate applies all pending migrations. The voting and ranking schemas are created only if
// they do not exist yet, so a role without CREATE privilege on the database can still migrate a schema
// it already owns.
func Migrate(ctx context.Context, databaseURL string, logger goose.Logger) error {
	connCfg, err := pgx.ParseConfig(databaseURL)
	if err != nil {
		return fmt.Errorf("parse database url: %w", err)
	}
	db := stdlib.OpenDB(*connCfg)
	defer db.Close()

	for _, schema := range []string{"voting", "ranking", "integrity"} {
		if err := ensureSchema(ctx, db, schema); err != nil {
			return err
		}
	}

	goose.SetBaseFS(migrations.FS)
	goose.SetTableName("voting.goose_db_version")
	goose.SetLogger(logger)
	if err := goose.SetDialect("postgres"); err != nil {
		return err
	}
	if err := goose.UpContext(ctx, db, "."); err != nil {
		return fmt.Errorf("apply migrations: %w", err)
	}
	return nil
}

func ensureSchema(ctx context.Context, db *sql.DB, name string) error {
	var exists bool
	if err := db.QueryRowContext(ctx,
		`SELECT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = $1)`, name).Scan(&exists); err != nil {
		return fmt.Errorf("check schema %s: %w", name, err)
	}
	if exists {
		return nil
	}
	if _, err := db.ExecContext(ctx, `CREATE SCHEMA `+pgx.Identifier{name}.Sanitize()); err != nil {
		return fmt.Errorf("create schema %s: %w", name, err)
	}
	return nil
}
