// Package migrations embeds the SQL migrations for the voting schema.
package migrations

import "embed"

// FS contains goose migration files.
//
//go:embed *.sql
var FS embed.FS
