// Package testdb creates throwaway, fully migrated PostgreSQL databases for integration tests.
//
// It connects to VOTEE_TEST_ADMIN_DATABASE_URL (default: the docker-compose instance) and
// creates a uniquely named database per test package, so packages can run in parallel.
package testdb

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"net/url"
	"os"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pressly/goose/v3"

	"github.com/votee/voting-service/internal/platform/postgres"
)

const defaultAdminURL = "postgres://postgres:postgres@localhost:15432/postgres?sslmode=disable"

// Database is a temporary database. Call Drop when done.
type Database struct {
	URL      string
	name     string
	adminURL string
}

// Create creates and migrates a new database.
func Create(ctx context.Context) (*Database, error) {
	adminURL := os.Getenv("VOTEE_TEST_ADMIN_DATABASE_URL")
	if adminURL == "" {
		adminURL = defaultAdminURL
	}
	suffix := make([]byte, 6)
	if _, err := rand.Read(suffix); err != nil {
		return nil, err
	}
	name := "votee_test_" + hex.EncodeToString(suffix)

	admin, err := pgx.Connect(ctx, adminURL)
	if err != nil {
		return nil, fmt.Errorf("connect to test PostgreSQL (is `make infra-up` running?): %w", err)
	}
	defer admin.Close(ctx)
	if _, err := admin.Exec(ctx, "CREATE DATABASE "+pgx.Identifier{name}.Sanitize()); err != nil {
		return nil, fmt.Errorf("create test database: %w", err)
	}

	u, err := url.Parse(adminURL)
	if err != nil {
		return nil, err
	}
	u.Path = "/" + name
	db := &Database{URL: u.String(), name: name, adminURL: adminURL}

	if err := postgres.Migrate(ctx, db.URL, goose.NopLogger()); err != nil {
		db.Drop()
		return nil, err
	}
	return db, nil
}

// Drop removes the database, terminating remaining connections.
func (d *Database) Drop() {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	admin, err := pgx.Connect(ctx, d.adminURL)
	if err != nil {
		fmt.Fprintf(os.Stderr, "testdb: drop %s: %v\n", d.name, err)
		return
	}
	defer admin.Close(ctx)
	if _, err := admin.Exec(ctx, "DROP DATABASE IF EXISTS "+pgx.Identifier{d.name}.Sanitize()+" WITH (FORCE)"); err != nil {
		fmt.Fprintf(os.Stderr, "testdb: drop %s: %v\n", d.name, err)
	}
}
