package app_test

import (
	"context"
	"errors"
	"fmt"
	"maps"
	"slices"
	"sync"
	"time"

	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/voting"
	"github.com/votee/voting-service/internal/voting/app"
)

// memStore is an in-memory implementation of the app ports. InTx is serialized and rolls
// back every change if fn fails, which is enough to exercise the use-case logic; concurrency
// and SQL semantics are covered by the pgstore integration tests.
type memStore struct {
	mu        sync.Mutex
	now       time.Time
	campaign  voting.CampaignSnapshot
	candidate voting.CandidateSnapshot
	blocked   map[string]bool // actors a fraud review barred from the campaign
	state     memState
}

type memState struct {
	idem     map[voting.IdempotencyScope]app.IdempotencyRecord
	quota    map[string]int
	votes    map[uuid.UUID]voting.Vote
	attempts map[uuid.UUID]voting.Attempt
	outbox   []app.OutboxEvent
}

func (s memState) clone() memState {
	return memState{idem: maps.Clone(s.idem), quota: maps.Clone(s.quota), votes: maps.Clone(s.votes),
		attempts: maps.Clone(s.attempts), outbox: slices.Clone(s.outbox)}
}

func newMemStore(now time.Time, campaign voting.CampaignSnapshot, candidate voting.CandidateSnapshot) *memStore {
	return &memStore{now: now, campaign: campaign, candidate: candidate, state: memState{
		idem: map[voting.IdempotencyScope]app.IdempotencyRecord{}, quota: map[string]int{},
		votes: map[uuid.UUID]voting.Vote{}, attempts: map[uuid.UUID]voting.Attempt{},
	}}
}

func (m *memStore) InTx(_ context.Context, fn func(app.Tx) error) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	saved := m.state.clone()
	if err := fn(memTx{m}); err != nil {
		m.state = saved
		return err
	}
	return nil
}

func (m *memStore) eventTypes() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []string
	for _, e := range m.state.outbox {
		out = append(out, e.Type)
	}
	return out
}

func (m *memStore) attempts() []voting.Attempt {
	m.mu.Lock()
	defer m.mu.Unlock()
	return slices.Collect(maps.Values(m.state.attempts))
}

type memTx struct{ m *memStore }

func (t memTx) Now(context.Context) (time.Time, error) { return t.m.now, nil }

func (t memTx) ClaimIdempotencyKey(_ context.Context, s voting.IdempotencyScope, fp []byte, _, _ time.Time) (bool, error) {
	if _, ok := t.m.state.idem[s]; ok {
		return false, nil
	}
	t.m.state.idem[s] = app.IdempotencyRecord{Fingerprint: fp, Status: app.IdempotencyInProgress}
	return true, nil
}

func (t memTx) ReadIdempotency(_ context.Context, s voting.IdempotencyScope) (app.IdempotencyRecord, error) {
	r, ok := t.m.state.idem[s]
	if !ok {
		return r, app.ErrIdempotencyRecordGone
	}
	return r, nil
}

func (t memTx) update(s voting.IdempotencyScope, f func(*app.IdempotencyRecord)) {
	r := t.m.state.idem[s]
	f(&r)
	t.m.state.idem[s] = r
}

func (t memTx) CompleteAccepted(_ context.Context, s voting.IdempotencyScope, voteID uuid.UUID) error {
	o := voting.OutcomeAccepted
	t.update(s, func(r *app.IdempotencyRecord) { r.Status, r.Outcome, r.VoteID = app.IdempotencyCompleted, &o, &voteID })
	return nil
}

func (t memTx) CompleteRejected(_ context.Context, s voting.IdempotencyScope, code voting.RejectionCode) error {
	o := voting.OutcomeRejected
	t.update(s, func(r *app.IdempotencyRecord) {
		r.Status, r.Outcome, r.RejectionCode = app.IdempotencyCompleted, &o, &code
	})
	return nil
}

func (t memTx) MarkIdempotencyPending(_ context.Context, s voting.IdempotencyScope, attemptID uuid.UUID) error {
	t.update(s, func(r *app.IdempotencyRecord) { r.Status, r.AttemptID = app.IdempotencyPending, &attemptID })
	return nil
}

func (t memTx) LoadCampaignAndCandidate(_ context.Context, campaignID, candidateID uuid.UUID) (voting.CampaignSnapshot, voting.CandidateSnapshot, error) {
	if campaignID != t.m.campaign.CampaignID {
		return voting.CampaignSnapshot{}, voting.CandidateSnapshot{}, voting.ErrCampaignNotFound
	}
	if candidateID != t.m.candidate.CandidateID {
		return voting.CampaignSnapshot{}, voting.CandidateSnapshot{}, voting.ErrCandidateNotFound
	}
	return t.m.campaign, t.m.candidate, nil
}

func (t memTx) ActorBlocked(_ context.Context, _ uuid.UUID, actorID string) (bool, error) {
	return t.m.blocked[actorID], nil
}

func (t memTx) ClaimQuotas(_ context.Context, _ string, _ uuid.UUID, claims []voting.QuotaClaim, _ time.Time) (bool, error) {
	for _, c := range claims {
		if t.m.state.quota[c.ScopeKey]+c.Amount > c.Limit {
			return false, nil
		}
	}
	for _, c := range claims {
		t.m.state.quota[c.ScopeKey] += c.Amount
	}
	return true, nil
}

func (t memTx) InsertVote(_ context.Context, v voting.Vote) (int64, error) {
	t.m.state.votes[v.VoteID] = v
	return int64(len(t.m.state.votes)), nil
}

func (t memTx) LoadVote(_ context.Context, id uuid.UUID) (voting.Vote, error) {
	v, ok := t.m.state.votes[id]
	if !ok {
		return v, fmt.Errorf("vote %s not found", id)
	}
	return v, nil
}

func (t memTx) CreateAttempt(_ context.Context, a voting.Attempt) error {
	t.m.state.attempts[a.ID] = a
	return nil
}

func (t memTx) GetAttempt(_ context.Context, id uuid.UUID) (voting.Attempt, error) {
	a, ok := t.m.state.attempts[id]
	if !ok {
		return a, voting.ErrAttemptNotFound
	}
	return a, nil
}

func (t memTx) LockAttempt(ctx context.Context, id uuid.UUID) (voting.Attempt, error) {
	return t.GetAttempt(ctx, id)
}

func (t memTx) LockStaleAttempts(_ context.Context, cutoff time.Time, limit int) ([]voting.Attempt, error) {
	var out []voting.Attempt
	for _, a := range t.m.state.attempts {
		if a.State.Pending() && a.CreatedAt.Before(cutoff) && len(out) < limit {
			out = append(out, a)
		}
	}
	return out, nil
}

func (t memTx) setAttempt(id uuid.UUID, f func(*voting.Attempt)) error {
	a, ok := t.m.state.attempts[id]
	if !ok {
		return errors.New("no attempt")
	}
	f(&a)
	t.m.state.attempts[id] = a
	return nil
}

func (t memTx) MarkAttemptReserved(_ context.Context, id, reservationID uuid.UUID, _ time.Time) error {
	return t.setAttempt(id, func(a *voting.Attempt) { a.State, a.ReservationID = voting.AttemptReserved, &reservationID })
}

func (t memTx) MarkAttemptAccepted(_ context.Context, id, voteID uuid.UUID, _ time.Time) error {
	return t.setAttempt(id, func(a *voting.Attempt) { a.State, a.VoteID = voting.AttemptAccepted, &voteID })
}

func (t memTx) FinishAttempt(_ context.Context, id uuid.UUID, state voting.AttemptState, code voting.RejectionCode, _ time.Time) error {
	return t.setAttempt(id, func(a *voting.Attempt) {
		if a.State.Pending() {
			a.State, a.Rejection = state, &code
		}
	})
}

func (t memTx) AppendOutbox(_ context.Context, e app.OutboxEvent) error {
	t.m.state.outbox = append(t.m.state.outbox, e)
	return nil
}

// scriptedCredit answers reservations with the next scripted error (nil = success).
type scriptedCredit struct {
	mu        sync.Mutex
	errs      []error
	keys      []uuid.UUID
	campaigns []uuid.UUID
	granted   map[uuid.UUID]voting.Reservation
}

func (c *scriptedCredit) Reserve(_ context.Context, req voting.ReservationRequest) (voting.Reservation, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.keys = append(c.keys, req.ReservationKey)
	c.campaigns = append(c.campaigns, req.CampaignID)
	if len(c.errs) > 0 {
		err := c.errs[0]
		c.errs = c.errs[1:]
		if err != nil {
			return voting.Reservation{}, err
		}
	}
	if c.granted == nil {
		c.granted = map[uuid.UUID]voting.Reservation{}
	}
	r, ok := c.granted[req.ReservationKey]
	if !ok {
		r = voting.Reservation{ReservationID: uuid.New(), State: "RESERVED"}
		c.granted[req.ReservationKey] = r
	}
	return r, nil
}
