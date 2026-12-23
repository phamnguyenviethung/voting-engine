package pgstore

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

const finalizeLockNamespace int32 = 0x46494e4c // "FINL"

// ComputeFinalTally computes the final ranking of a campaign from the authoritative ledger. Withdrawn candidates are
// not ranked; their votes stay in the ledger.
//
// Safety: it runs only when (1) the local campaign snapshot is at least as new as the
// finalization request and closed, so this instance accepts no more votes, and (2) the
// transaction clock is past ends_at + grace, with grace > transaction_timeout, so no vote
// transaction that started before ends_at can still commit.
//
// Idempotent: if the latest version already covers the current ledger (same watermark), that
// version is returned and nothing new is published.
func (s *Store) ComputeFinalTally(ctx context.Context, req events.FinalizationRequestedV1, grace time.Duration) (voting.FinalTally, bool, error) {
	var out voting.FinalTally
	created := false
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock($1, hashtext($2::text))`, finalizeLockNamespace, req.CampaignID); err != nil {
			return err
		}
		var status string
		var version int64
		var endsAt time.Time
		var barrierPassed bool
		err := tx.QueryRow(ctx, `
			SELECT status, snapshot_version, ends_at, now() >= ends_at + make_interval(secs => $2)
			  FROM voting.campaign_snapshot WHERE campaign_id = $1`, req.CampaignID, grace.Seconds(),
		).Scan(&status, &version, &endsAt, &barrierPassed)
		if errors.Is(err, pgx.ErrNoRows) {
			return voting.ErrNotCaughtUp
		}
		if err != nil {
			return err
		}
		switch {
		case version < req.SnapshotVersion:
			return voting.ErrNotCaughtUp
		case status != string(voting.CampaignEnded) && status != string(voting.CampaignFinalizing) &&
			status != string(voting.CampaignFinalized) && status != string(voting.CampaignCertified):
			return fmt.Errorf("%w: status %s", voting.ErrCampaignNotClosed, status)
		case !barrierPassed:
			return voting.ErrBarrierNotPassed
		}
		out, created, err = computeTallyVersion(ctx, tx, req.CampaignID, "finalization")
		return err
	})
	return out, created, err
}

// computeTallyVersion writes a new tally version if the ledger changed since the latest one.
func computeTallyVersion(ctx context.Context, tx pgx.Tx, campaignID uuid.UUID, reason string) (voting.FinalTally, bool, error) {
	var watermark, entries int64
	if err := tx.QueryRow(ctx, `
		SELECT coalesce(max(entry_id), 0), count(*) FROM voting.vote_ledger_entry WHERE campaign_id = $1`,
		campaignID).Scan(&watermark, &entries); err != nil {
		return voting.FinalTally{}, false, err
	}
	latest, err := loadFinalTally(ctx, tx, campaignID, 0)
	if err == nil && latest.LedgerWatermark == watermark {
		return latest, false, nil
	}
	if err != nil && !errors.Is(err, voting.ErrNoFinalTally) {
		return voting.FinalTally{}, false, err
	}
	next := latest.TallyVersion + 1

	// One statement → one snapshot: run, rows and checksum all describe the same ledger state
	// (bounded by the watermark read above, as the ledger is append-only).
	var checksum string
	var computedAt time.Time
	err = tx.QueryRow(ctx, `
		WITH totals AS (
		    SELECT l.candidate_id,
		           sum(l.points_delta)::bigint AS points,
		           sum(CASE l.entry_type WHEN 'VOTE_ACCEPTED' THEN v.vote_count ELSE -v.vote_count END)::bigint AS votes
		      FROM voting.vote_ledger_entry l JOIN voting.vote v ON v.vote_id = l.vote_id
		     WHERE l.campaign_id = $1 AND l.entry_id <= $3
		       AND NOT EXISTS (SELECT 1 FROM voting.candidate_snapshot w
		                        WHERE w.campaign_id = $1 AND w.candidate_id = l.candidate_id AND w.status = 'WITHDRAWN')
		     GROUP BY l.candidate_id
		), ranked AS (
		    SELECT candidate_id, points, votes, rank() OVER (ORDER BY points DESC) AS rnk FROM totals
		), digest AS (
		    SELECT md5(coalesce(string_agg(candidate_id::text || ':' || points || ':' || votes, ',' ORDER BY candidate_id), '')) AS checksum
		      FROM ranked
		), run AS (
		    INSERT INTO voting.final_tally_run (campaign_id, tally_version, ledger_watermark, entry_count, checksum, reason, computed_at)
		    SELECT $1, $2, $3, $4, checksum, $5, now() FROM digest
		    RETURNING checksum, computed_at
		), rows AS (
		    INSERT INTO voting.final_tally (campaign_id, tally_version, candidate_id, rank, points, vote_count)
		    SELECT $1, $2, candidate_id, rnk, points, votes FROM ranked
		    RETURNING 1
		)
		SELECT checksum, computed_at FROM run, (SELECT count(*) FROM rows) r`,
		campaignID, next, watermark, entries, reason).Scan(&checksum, &computedAt)
	if err != nil {
		return voting.FinalTally{}, false, fmt.Errorf("write final tally: %w", err)
	}
	tally, err := loadFinalTally(ctx, tx, campaignID, next)
	if err != nil {
		return voting.FinalTally{}, false, err
	}

	standings := make([]events.FinalStanding, len(tally.Standings))
	for i, s := range tally.Standings {
		standings[i] = events.FinalStanding{Rank: s.Rank, CandidateID: s.CandidateID, Points: s.Points, VoteCount: s.VoteCount}
	}
	if err := insertOutbox(ctx, tx, app.OutboxEvent{
		Type: events.TypeFinalTallyComputed, AggregateType: "campaign", AggregateID: campaignID.String(),
		PartitionKey: campaignID.String(), OccurredAt: computedAt,
		Payload: events.FinalTallyComputedV1{CampaignID: campaignID, TallyVersion: next, Checksum: checksum, LedgerWatermark: watermark,
			EntryCount: entries, Reason: reason, ComputedAt: computedAt.UTC(), Standings: standings},
	}); err != nil {
		return voting.FinalTally{}, false, err
	}
	return tally, true, nil
}

// FinalTally returns the latest final tally version of a campaign.
func (s *Store) FinalTally(ctx context.Context, campaignID uuid.UUID) (voting.FinalTally, error) {
	var out voting.FinalTally
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{AccessMode: pgx.ReadOnly}, func(tx pgx.Tx) error {
		var err error
		out, err = loadFinalTally(ctx, tx, campaignID, 0)
		return err
	})
	return out, err
}

// ResultOfficial reports whether the campaign's final result is official (CERTIFIED, or FINALIZED without a review
// period). An unknown campaign has no official result.
func (s *Store) ResultOfficial(ctx context.Context, campaignID uuid.UUID) (bool, error) {
	snap := voting.CampaignSnapshot{CampaignID: campaignID}
	var status string
	err := s.pool.QueryRow(ctx, `SELECT status, rules FROM voting.campaign_snapshot WHERE campaign_id = $1`, campaignID).
		Scan(&status, &snap.Rules)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	snap.Status = voting.CampaignStatus(status)
	return snap.ResultOfficial(), nil
}

// loadFinalTally loads version (0 = latest).
func loadFinalTally(ctx context.Context, tx pgx.Tx, campaignID uuid.UUID, version int) (voting.FinalTally, error) {
	t := voting.FinalTally{CampaignID: campaignID}
	err := tx.QueryRow(ctx, `
		SELECT tally_version, ledger_watermark, entry_count, checksum, reason, computed_at
		  FROM voting.final_tally_run
		 WHERE campaign_id = $1 AND ($2 = 0 OR tally_version = $2)
		 ORDER BY tally_version DESC LIMIT 1`, campaignID, version,
	).Scan(&t.TallyVersion, &t.LedgerWatermark, &t.EntryCount, &t.Checksum, &t.Reason, &t.ComputedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return t, voting.ErrNoFinalTally
	}
	if err != nil {
		return t, err
	}
	t.ComputedAt = t.ComputedAt.UTC()
	rows, err := tx.Query(ctx, `
		SELECT rank, candidate_id, points, vote_count FROM voting.final_tally
		 WHERE campaign_id = $1 AND tally_version = $2 ORDER BY rank, candidate_id`, campaignID, t.TallyVersion)
	if err != nil {
		return t, err
	}
	t.Standings, err = pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.FinalStanding, error) {
		var s voting.FinalStanding
		return s, r.Scan(&s.Rank, &s.CandidateID, &s.Points, &s.VoteCount)
	})
	return t, err
}

// ActorVoteIDs lists the votes the actors cast in a campaign, in acceptance order.
func (s *Store) ActorVoteIDs(ctx context.Context, campaignID uuid.UUID, actorIDs []string) ([]uuid.UUID, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT vote_id FROM voting.vote WHERE campaign_id = $1 AND actor_id = ANY($2) ORDER BY accepted_at, vote_id`,
		campaignID, actorIDs)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[uuid.UUID])
}

// InvalidateVote corrects an accepted vote by appending a compensating ledger entry; the vote
// row itself is never modified. If the campaign already has a final tally, a new version is
// computed in the same transaction. Quota is not refunded and paid credit is not returned
// (refunds are a separate business process).
func (s *Store) InvalidateVote(ctx context.Context, voteID uuid.UUID, by, reason string) (voting.Invalidation, error) {
	if reason == "" || by == "" {
		return voting.Invalidation{}, &voting.ValidationError{Reason: "a reason and who invalidates are required"}
	}
	var out voting.Invalidation
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		v, err := scanVote(tx.QueryRow(ctx, `SELECT `+voteColumns+` FROM voting.vote WHERE vote_id = $1`, voteID))
		if errors.Is(err, pgx.ErrNoRows) {
			return voting.ErrVoteNotFound
		}
		if err != nil {
			return err
		}
		// Serialize with finalization so a correction and a tally computation never interleave.
		if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock($1, hashtext($2::text))`, finalizeLockNamespace, v.CampaignID); err != nil {
			return err
		}
		now, err := txNow(ctx, tx)
		if err != nil {
			return err
		}
		out, err = appendInvalidation(ctx, tx, v, by, reason, now)
		if err != nil || out.AlreadyDone {
			return err
		}
		out.NewTally, err = correctFinalTally(ctx, tx, v.CampaignID, "correction: vote "+voteID.String()+" invalidated: "+reason)
		return err
	})
	return out, err
}

// invalidationBatch bounds one transaction of InvalidateVotes, which runs under the 5 s vote transaction timeout.
const invalidationBatch = 500

// InvalidateVotes invalidates votes of one campaign by one person with one reason, as a review decision does. Each batch
// of up to 500 votes is one transaction with one corrected final tally version, instead of one version per vote.
// Votes of other campaigns are refused; already invalidated votes are skipped. Returns how many were newly
// invalidated. A failure leaves earlier batches committed; repeating the call completes the rest.
func (s *Store) InvalidateVotes(ctx context.Context, campaignID uuid.UUID, voteIDs []uuid.UUID, by, reason string) (int, error) {
	if reason == "" || by == "" {
		return 0, &voting.ValidationError{Reason: "a reason and who invalidates are required"}
	}
	newly := 0
	for batch := range slices.Chunk(voteIDs, invalidationBatch) {
		n := 0
		err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
			n = 0
			if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock($1, hashtext($2::text))`, finalizeLockNamespace, campaignID); err != nil {
				return err
			}
			now, err := txNow(ctx, tx)
			if err != nil {
				return err
			}
			rows, err := tx.Query(ctx, `SELECT `+voteColumns+` FROM voting.vote WHERE vote_id = ANY($1) ORDER BY vote_id`, batch)
			if err != nil {
				return err
			}
			votes, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (voting.Vote, error) { return scanVote(r) })
			if err != nil {
				return err
			}
			if len(votes) != len(batch) {
				return voting.ErrVoteNotFound
			}
			for _, v := range votes {
				if v.CampaignID != campaignID {
					return &voting.ValidationError{Reason: fmt.Sprintf("vote %s belongs to another campaign", v.VoteID)}
				}
				inv, err := appendInvalidation(ctx, tx, v, by, reason, now)
				if err != nil {
					return err
				}
				if !inv.AlreadyDone {
					n++
				}
			}
			if n == 0 {
				return nil
			}
			_, err = correctFinalTally(ctx, tx, campaignID, fmt.Sprintf("correction: %d votes invalidated: %s", n, reason))
			return err
		})
		if err != nil {
			return newly, err
		}
		newly += n
	}
	return newly, nil
}

// appendInvalidation appends the VOTE_INVALIDATED ledger entry and event of a vote, or reports it as already done.
func appendInvalidation(ctx context.Context, tx pgx.Tx, v voting.Vote, by, reason string, now time.Time) (voting.Invalidation, error) {
	out := voting.Invalidation{VoteID: v.VoteID, PointsDelta: -v.Points}
	err := tx.QueryRow(ctx, `
		INSERT INTO voting.vote_ledger_entry (vote_id, campaign_id, candidate_id, entry_type, points_delta, created_at, reason, invalidated_by)
		VALUES ($1, $2, $3, 'VOTE_INVALIDATED', $4, $5, $6, $7)
		ON CONFLICT (vote_id, entry_type) DO NOTHING
		RETURNING entry_id`, v.VoteID, v.CampaignID, v.CandidateID, -v.Points, now, reason, by).Scan(&out.LedgerEntryID)
	if errors.Is(err, pgx.ErrNoRows) {
		out.AlreadyDone = true
		return out, tx.QueryRow(ctx, `SELECT entry_id FROM voting.vote_ledger_entry WHERE vote_id = $1 AND entry_type = 'VOTE_INVALIDATED'`,
			v.VoteID).Scan(&out.LedgerEntryID)
	}
	if err != nil {
		return out, fmt.Errorf("insert invalidation: %w", err)
	}
	return out, insertOutbox(ctx, tx, app.OutboxEvent{
		Type: events.TypeVoteInvalidated, AggregateType: "vote", AggregateID: v.VoteID.String(),
		PartitionKey: v.CandidateID.String(), OccurredAt: now,
		Payload: events.VoteInvalidatedV1{VoteID: v.VoteID, CampaignID: v.CampaignID, CandidateID: v.CandidateID,
			LedgerEntryID: out.LedgerEntryID, PointsDelta: -v.Points, VoteCount: v.VoteCount, Reason: reason, InvalidatedAt: now},
	})
}

// correctFinalTally computes a new final tally version if the campaign already has one; nil otherwise.
func correctFinalTally(ctx context.Context, tx pgx.Tx, campaignID uuid.UUID, reason string) (*voting.FinalTally, error) {
	if _, err := loadFinalTally(ctx, tx, campaignID, 0); errors.Is(err, voting.ErrNoFinalTally) {
		return nil, nil
	} else if err != nil {
		return nil, err
	}
	t, _, err := computeTallyVersion(ctx, tx, campaignID, reason)
	if err != nil {
		return nil, err
	}
	return &t, nil
}
