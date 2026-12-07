// Package integritystore keeps integrity signals and review cases in PostgreSQL (schema integrity) and
// runs the detectors as SQL over the signals.
package integritystore

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/votee/voting-service/internal/events"
	"github.com/votee/voting-service/internal/integrity"
)

// Store implements integrity.CaseStore and the signal ingestion.
type Store struct {
	pool *pgxpool.Pool
}

// New returns a Store.
func New(pool *pgxpool.Pool) *Store { return &Store{pool: pool} }

// RecordSignals stores the signals of accepted votes; a redelivered vote is ignored (vote_id is the key).
func (s *Store) RecordSignals(ctx context.Context, signals []events.VoteSignalsRecordedV1) error {
	if len(signals) == 0 {
		return nil
	}
	batch := &pgx.Batch{}
	for _, v := range signals {
		batch.Queue(`
			INSERT INTO integrity.vote_signal (vote_id, campaign_id, candidate_id, actor_id, actor_type, account_created_at,
			    vote_type, vote_count, points, accepted_at, network_key, user_agent_family, asn, hosting_network)
			VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14)
			ON CONFLICT (vote_id) DO NOTHING`,
			v.VoteID, v.CampaignID, v.CandidateID, v.ActorID, v.ActorType, v.AccountCreatedAt, v.VoteType, v.VoteCount,
			v.Points, v.AcceptedAt, v.NetworkKey, v.UserAgentFamily, int64(v.ASN), v.HostingNetwork)
	}
	return pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		return tx.SendBatch(ctx, batch).Close()
	})
}

// CampaignsWithSignalsSince lists campaigns that received votes with signals after since: the ones worth scanning.
func (s *Store) CampaignsWithSignalsSince(ctx context.Context, since time.Time) ([]uuid.UUID, error) {
	rows, err := s.pool.Query(ctx, `
		SELECT DISTINCT campaign_id FROM integrity.vote_signal WHERE accepted_at > $1 ORDER BY campaign_id`, since)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[uuid.UUID])
}

// PurgeSignals deletes signals recorded before cutoff, in small batches; returns how many were deleted. Cases keep
// their evidence, so a decision stays explainable after its signals are gone.
func (s *Store) PurgeSignals(ctx context.Context, cutoff time.Time, batchSize int) (int, error) {
	total := 0
	for {
		tag, err := s.pool.Exec(ctx, `
			DELETE FROM integrity.vote_signal WHERE vote_id IN (
			    SELECT vote_id FROM integrity.vote_signal WHERE recorded_at < $1 LIMIT $2)`, cutoff, batchSize)
		if err != nil {
			return total, err
		}
		total += int(tag.RowsAffected())
		if tag.RowsAffected() < int64(batchSize) {
			return total, nil
		}
	}
}

// finding is one detector result: a subject, its score and evidence, and the actors a confirmation would cover.
type finding struct {
	subject  string
	score    int
	evidence []byte
	members  []string
}

// Scan runs every detector for the campaign in one transaction and upserts the findings as cases. A finding for a
// subject whose case was already decided changes nothing.
func (s *Store) Scan(ctx context.Context, campaignID uuid.UUID, t integrity.Thresholds) (int, error) {
	touched := 0
	err := pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{}, func(tx pgx.Tx) error {
		touched = 0
		detectors := []struct {
			rule integrity.Rule
			sql  string
			args []any
		}{
			{integrity.RuleNetworkConcentration, networkConcentrationSQL, []any{campaignID, t.NetworkMinActors, t.NetworkMinShare}},
			{integrity.RuleRegularInterval, regularIntervalSQL, []any{campaignID, t.IntervalMinGaps, t.IntervalMinMeanGap.Seconds(), t.IntervalMaxCV}},
			{integrity.RuleNewAccountCohort, newAccountCohortSQL, []any{campaignID, t.CohortMinAccounts, t.CohortMaxAgeAtVote.Seconds(),
				t.CohortBucket.Seconds(), t.CohortMinShare}},
			{integrity.RuleCandidateShareSpike, candidateShareSpikeSQL, []any{campaignID, t.SpikeWindowPoints, t.SpikeMinWindows,
				t.SpikeMinLift, t.SpikeMinZ}},
			{integrity.RuleHostingNetwork, hostingNetworkSQL, []any{campaignID, t.HostingMinActors}},
		}
		for _, d := range detectors {
			rows, err := tx.Query(ctx, d.sql, d.args...)
			if err != nil {
				return fmt.Errorf("detector %s: %w", d.rule, err)
			}
			findings, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (finding, error) {
				var f finding
				err := r.Scan(&f.subject, &f.score, &f.evidence, &f.members)
				return f, err
			})
			if err != nil {
				return fmt.Errorf("detector %s: %w", d.rule, err)
			}
			for _, f := range findings {
				ok, err := upsertCase(ctx, tx, campaignID, d.rule, f)
				if err != nil {
					return err
				}
				if ok {
					touched++
				}
			}
		}
		return nil
	})
	return touched, err
}

func upsertCase(ctx context.Context, tx pgx.Tx, campaignID uuid.UUID, rule integrity.Rule, f finding) (bool, error) {
	score := min(max(f.score, 0), 100)
	var caseID uuid.UUID
	err := tx.QueryRow(ctx, `
		INSERT INTO integrity.review_case (case_id, campaign_id, rule, subject_key, score, evidence, status, created_at, updated_at)
		VALUES ($1, $2, $3, $4, $5, $6, 'OPEN', now(), now())
		ON CONFLICT (campaign_id, rule, subject_key) DO UPDATE
		   SET score = EXCLUDED.score, evidence = EXCLUDED.evidence, updated_at = now()
		 WHERE integrity.review_case.status = 'OPEN'
		RETURNING case_id`, uuid.Must(uuid.NewV7()), campaignID, string(rule), f.subject, score, f.evidence).Scan(&caseID)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil // decided earlier: left as it was
	}
	if err != nil {
		return false, fmt.Errorf("upsert case: %w", err)
	}
	if len(f.members) > 0 {
		if _, err := tx.Exec(ctx, `
			INSERT INTO integrity.review_case_member (case_id, actor_id) SELECT $1, unnest($2::text[])
			ON CONFLICT DO NOTHING`, caseID, f.members); err != nil {
			return false, fmt.Errorf("case members: %w", err)
		}
	}
	return true, nil
}

const caseColumns = `c.case_id, c.campaign_id, c.rule, c.subject_key, c.score, c.evidence, c.status, c.created_at, c.updated_at,
	coalesce(c.decided_by, ''), coalesce(c.decision_reason, ''), c.decided_at, c.invalidated_votes,
	(SELECT count(*) FROM integrity.review_case_member m WHERE m.case_id = c.case_id)`

func scanCase(r pgx.Row) (integrity.Case, error) {
	var c integrity.Case
	var rule, status string
	var evidence []byte
	err := r.Scan(&c.CaseID, &c.CampaignID, &rule, &c.SubjectKey, &c.Score, &evidence, &status, &c.CreatedAt, &c.UpdatedAt,
		&c.DecidedBy, &c.DecisionReason, &c.DecidedAt, &c.Invalidated, &c.MemberCount)
	c.Rule, c.Status, c.Evidence = integrity.Rule(rule), integrity.CaseStatus(status), json.RawMessage(evidence)
	c.CreatedAt, c.UpdatedAt = c.CreatedAt.UTC(), c.UpdatedAt.UTC()
	if c.DecidedAt != nil {
		at := c.DecidedAt.UTC()
		c.DecidedAt = &at
	}
	return c, err
}

// ListCases lists the cases of a campaign, highest score first; an empty status lists all. Members are not listed.
func (s *Store) ListCases(ctx context.Context, campaignID uuid.UUID, status integrity.CaseStatus) ([]integrity.Case, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+caseColumns+` FROM integrity.review_case c
		WHERE c.campaign_id = $1 AND ($2 = '' OR c.status = $2) ORDER BY c.score DESC, c.created_at, c.case_id`,
		campaignID, string(status))
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (integrity.Case, error) { return scanCase(r) })
}

// CountBlockingCases counts the open cases of a campaign that name at least one actor.
func (s *Store) CountBlockingCases(ctx context.Context, campaignID uuid.UUID) (int, error) {
	var n int
	err := s.pool.QueryRow(ctx, `
		SELECT count(*) FROM integrity.review_case c
		 WHERE c.campaign_id = $1 AND c.status = 'OPEN'
		   AND EXISTS (SELECT 1 FROM integrity.review_case_member m WHERE m.case_id = c.case_id)`, campaignID).Scan(&n)
	return n, err
}

// HasSignals reports whether any signal of the campaign is stored.
func (s *Store) HasSignals(ctx context.Context, campaignID uuid.UUID) (bool, error) {
	var found bool
	err := s.pool.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM integrity.vote_signal WHERE campaign_id = $1)`, campaignID).Scan(&found)
	return found, err
}

// GetCase returns a case with its members.
func (s *Store) GetCase(ctx context.Context, caseID uuid.UUID) (integrity.Case, error) {
	c, err := scanCase(s.pool.QueryRow(ctx, `SELECT `+caseColumns+` FROM integrity.review_case c WHERE c.case_id = $1`, caseID))
	if errors.Is(err, pgx.ErrNoRows) {
		return c, integrity.ErrCaseNotFound
	}
	if err != nil {
		return c, err
	}
	rows, err := s.pool.Query(ctx, `SELECT actor_id FROM integrity.review_case_member WHERE case_id = $1 ORDER BY actor_id`, caseID)
	if err != nil {
		return c, err
	}
	c.Members, err = pgx.CollectRows(rows, pgx.RowTo[string])
	return c, err
}

// CloseCase records a decision on an OPEN case; ErrCaseAlreadyDecided if another decision won.
func (s *Store) CloseCase(ctx context.Context, caseID uuid.UUID, status integrity.CaseStatus, d integrity.Decision, invalidated int) (integrity.Case, error) {
	tag, err := s.pool.Exec(ctx, `
		UPDATE integrity.review_case
		   SET status = $2, decided_by = $3, decision_reason = $4, decided_at = now(), updated_at = now(), invalidated_votes = $5
		 WHERE case_id = $1 AND status = 'OPEN'`, caseID, string(status), d.DecidedBy, d.Reason, invalidated)
	if err != nil {
		return integrity.Case{}, err
	}
	c, err := s.GetCase(ctx, caseID)
	if err != nil {
		return c, err
	}
	if tag.RowsAffected() == 0 {
		return c, integrity.ErrCaseAlreadyDecided
	}
	return c, nil
}
