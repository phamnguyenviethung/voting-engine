package pgstore_test

import (
	"context"
	"errors"
	"testing"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgconn"
)

func TestVoteAndLedgerAreAppendOnly(t *testing.T) {
	f := newFixture(t, nil)
	res := mustCast(t, f.store, f.cmd("audit-"+uuid.NewString(), "k1", 0, 1))
	id := res.Vote.VoteID

	statements := map[string]string{
		"update vote":     `UPDATE voting.vote SET points = 999 WHERE vote_id = $1`,
		"delete vote":     `DELETE FROM voting.vote WHERE vote_id = $1`,
		"update ledger":   `UPDATE voting.vote_ledger_entry SET points_delta = 999 WHERE vote_id = $1`,
		"delete ledger":   `DELETE FROM voting.vote_ledger_entry WHERE vote_id = $1`,
		"truncate vote":   `TRUNCATE voting.vote CASCADE`,
		"truncate ledger": `TRUNCATE voting.vote_ledger_entry`,
	}
	for name, sql := range statements {
		t.Run(name, func(t *testing.T) {
			var args []any
			if !isTruncate(sql) {
				args = []any{id}
			}
			_, err := testPool.Exec(context.Background(), sql, args...)
			var pgErr *pgconn.PgError
			if !errors.As(err, &pgErr) || pgErr.Code != "23001" {
				t.Fatalf("err = %v, want restrict_violation (23001)", err)
			}
		})
	}
	if n := countRows(t, `SELECT points FROM voting.vote WHERE vote_id = $1`, id); n != 1 {
		t.Fatalf("vote was modified: points = %d", n)
	}
}

func isTruncate(sql string) bool { return len(sql) >= 8 && sql[:8] == "TRUNCATE" }
