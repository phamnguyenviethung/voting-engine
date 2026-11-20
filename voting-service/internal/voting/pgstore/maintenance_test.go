package pgstore_test

import (
	"context"
	"fmt"
	"testing"

	"github.com/google/uuid"
)

func TestDeleteExpiredIdempotencyRecords(t *testing.T) {
	f := newFixture(t, nil)
	ctx := context.Background()
	actor := "cleanup-" + uuid.NewString()

	// A live record created through the normal path must survive.
	mustCast(t, f.votes, f.cmd(actor, "live", 0, 1))

	for i := range 5 {
		if _, err := testPool.Exec(ctx, `
			INSERT INTO voting.idempotency_record
			    (actor_id, campaign_id, operation, idempotency_key, request_fingerprint, status, outcome,
			     rejection_code, created_at, expires_at)
			VALUES ($1, $2, 'CAST_VOTE', $3, '\x00', 'COMPLETED', 'REJECTED', 'QUOTA_EXCEEDED',
			        now() - interval '8 days', now() - interval '1 day')`,
			actor, f.campaign.CampaignID, fmt.Sprintf("expired-%d", i)); err != nil {
			t.Fatal(err)
		}
	}

	deleted, err := f.store.DeleteExpiredIdempotencyRecords(ctx, 2) // forces several batches
	if err != nil {
		t.Fatal(err)
	}
	if deleted < 5 {
		t.Fatalf("deleted = %d, want at least 5", deleted)
	}
	if n := countRows(t, `SELECT count(*) FROM voting.idempotency_record WHERE actor_id = $1`, actor); n != 1 {
		t.Fatalf("remaining records = %d, want 1 (the live one)", n)
	}

	// An expired key is a fresh attempt again.
	if res := mustCast(t, f.votes, f.cmd(actor, "expired-0", 0, 1)); res.Replayed {
		t.Fatalf("expired key replayed: %+v", res)
	}
}
