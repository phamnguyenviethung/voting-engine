package pgstore

import (
	"context"
	"fmt"
	"slices"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
)

// actorLockNamespace serializes a vote transaction of an actor with the transaction that blocks that actor: votes
// hold the lock shared, BlockActors holds it exclusively.
const actorLockNamespace int32 = 0x41435452 // "ACTR"

// blockBatch bounds the advisory locks and the duration of one transaction of BlockActors.
const blockBatch = 500

// ActorBlocked takes the actor's shared lock and then reads the block, as two statements in one round trip: under
// READ COMMITTED the second statement sees a block committed while the first one was waiting.
func (r txRepo) ActorBlocked(ctx context.Context, campaignID uuid.UUID, actorID string) (bool, error) {
	var b pgx.Batch
	b.Queue(`SELECT pg_advisory_xact_lock_shared($1, hashtext($2::text || $3::text))`, actorLockNamespace, campaignID, actorID)
	b.Queue(`SELECT EXISTS (SELECT 1 FROM voting.campaign_actor_block WHERE campaign_id = $1 AND actor_id = $2)`,
		campaignID, actorID)
	results := r.tx.SendBatch(ctx, &b)
	defer results.Close()
	if _, err := results.Exec(); err != nil {
		return false, fmt.Errorf("lock actor: %w", err)
	}
	var blocked bool
	if err := results.QueryRow().Scan(&blocked); err != nil {
		return false, fmt.Errorf("read actor block: %w", err)
	}
	return blocked, nil
}

// BlockActors bars actors from voting further in a campaign. It waits for their vote transactions in flight, so once
// it returns every vote they will ever have in the campaign is committed and visible. Actors already blocked keep
// their first reason. A failure leaves earlier batches committed; repeating the call completes the rest.
func (s *Store) BlockActors(ctx context.Context, campaignID uuid.UUID, actorIDs []string, reason string) error {
	sorted := slices.Sorted(slices.Values(actorIDs)) // one lock order for concurrent decisions
	for batch := range slices.Chunk(sorted, blockBatch) {
		err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
			if _, err := tx.Exec(ctx, `
				SELECT pg_advisory_xact_lock($1, hashtext($2::text || a.actor_id))
				  FROM unnest($3::text[]) AS a(actor_id)`, actorLockNamespace, campaignID, batch); err != nil {
				return err
			}
			_, err := tx.Exec(ctx, `
				INSERT INTO voting.campaign_actor_block (campaign_id, actor_id, reason, blocked_at)
				SELECT $1, a.actor_id, $2, now() FROM unnest($3::text[]) AS a(actor_id)
				ON CONFLICT DO NOTHING`, campaignID, reason, batch)
			return err
		})
		if err != nil {
			return fmt.Errorf("block actors: %w", err)
		}
	}
	return nil
}
