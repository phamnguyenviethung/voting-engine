// Command vote-migrate applies the voting schema migrations.
package main

import (
	"context"
	"log"
	"os"
	"time"

	"github.com/votee/vote-core/internal/platform/config"
	"github.com/votee/vote-core/internal/platform/postgres"
)

func main() {
	cfg, err := config.Load()
	if err != nil {
		log.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	if err := postgres.Migrate(ctx, cfg.DatabaseURL, log.New(os.Stdout, "", log.LstdFlags)); err != nil {
		log.Fatal(err)
	}
}
