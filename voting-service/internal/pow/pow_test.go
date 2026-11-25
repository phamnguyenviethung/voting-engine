package pow

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/votee/voting-service/internal/platform/testredis"
)

func TestChallengesAreSignedExpireAndNeedWork(t *testing.T) {
	now := time.Date(2026, 11, 25, 12, 0, 0, 0, time.UTC)
	iss := NewIssuer([]byte("secret"), 12, time.Minute)
	iss.now = func() time.Time { return now }
	c := iss.Issue()
	if c.Difficulty != 12 || !c.ExpiresAt.Equal(now.Add(time.Minute)) {
		t.Fatalf("challenge: %+v", c)
	}
	nonce := Solve(c)
	id, exp, err := iss.Verify(c.Token, nonce)
	if err != nil || id == "" || !exp.Equal(c.ExpiresAt) {
		t.Fatalf("valid solution: %q %v %v", id, exp, err)
	}

	weak := "0"
	for LeadingZeroBits(c.Token, weak) >= 12 {
		weak += "0"
	}
	if _, _, err := iss.Verify(c.Token, weak); !errors.Is(err, ErrNotEnough) {
		t.Fatalf("too little work: %v", err)
	}
	other := NewIssuer([]byte("another secret"), 12, time.Minute)
	if _, _, err := other.Verify(c.Token, nonce); !errors.Is(err, ErrBadSignature) {
		t.Fatalf("foreign challenge: %v", err)
	}
	tampered := "A" + c.Token[1:]
	if _, _, err := iss.Verify(tampered, nonce); !errors.Is(err, ErrBadSignature) && !errors.Is(err, ErrMalformed) {
		t.Fatalf("tampered challenge: %v", err)
	}
	if _, _, err := iss.Verify("garbage", nonce); !errors.Is(err, ErrMalformed) {
		t.Fatalf("garbage: %v", err)
	}
	iss.now = func() time.Time { return now.Add(time.Minute) }
	if _, _, err := iss.Verify(c.Token, nonce); !errors.Is(err, ErrExpired) {
		t.Fatalf("expired: %v", err)
	}
}

func TestRedisGuardAcceptsAChallengeOnce(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	g := NewRedisGuard(rdb, prefix)
	ctx := context.Background()
	until := time.Now().Add(time.Minute)
	if ok, err := g.FirstUse(ctx, "c1", until); !ok || err != nil {
		t.Fatalf("first use: %v %v", ok, err)
	}
	if ok, err := g.FirstUse(ctx, "c1", until); ok || err != nil {
		t.Fatalf("replay: %v %v", ok, err)
	}
	if ok, _ := g.FirstUse(ctx, "c2", until); !ok {
		t.Fatal("another challenge is independent")
	}
}
