package ratelimit

import (
	"context"
	"testing"
	"time"

	"github.com/votee/voting-service/internal/platform/testredis"
)

func TestFixedWindow(t *testing.T) {
	rdb, prefix := testredis.Client(t)
	l := New(rdb, prefix, 3, time.Second)
	ctx := context.Background()
	// Align to the start of a window so all calls land in the same one.
	time.Sleep(time.Until(time.Now().Truncate(time.Second).Add(time.Second)))

	for i := range 3 {
		if ok, _, err := l.Allow(ctx, "alice"); !ok || err != nil {
			t.Fatalf("request %d denied: %v", i, err)
		}
	}
	ok, retry, err := l.Allow(ctx, "alice")
	if ok || err != nil || retry <= 0 || retry > time.Second {
		t.Fatalf("4th request: ok=%v retry=%s err=%v", ok, retry, err)
	}
	if ok, _, _ := l.Allow(ctx, "bob"); !ok {
		t.Fatal("keys must be independent")
	}
	time.Sleep(time.Until(time.Now().Truncate(time.Second).Add(time.Second)))
	if ok, _, _ := l.Allow(ctx, "alice"); !ok {
		t.Fatal("next window must allow again")
	}
}
