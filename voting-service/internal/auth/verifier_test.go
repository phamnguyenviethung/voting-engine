package auth_test

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/votee/voting-service/internal/auth"
	"github.com/votee/voting-service/internal/auth/authtest"
	"github.com/votee/voting-service/internal/voting"
)

func TestVerifyAcceptsAValidToken(t *testing.T) {
	iss := authtest.NewIssuer("k1")
	v := iss.Verifier()
	p, err := v.Verify(context.Background(), iss.Verified("acc-1"))
	if err != nil {
		t.Fatal(err)
	}
	if p.Subject != "acc-1" || p.ActorType != "ACCOUNT" || p.Level != voting.IdentityVerifiedAccount || p.IsAdmin() || !p.OtpVerifiedAt.IsZero() {
		t.Fatalf("principal %+v", p)
	}
	verifiedAt := time.Now().Add(-30 * time.Second).Truncate(time.Second).UTC()
	pOtp, err := v.Verify(context.Background(), iss.OtpVerified("acc-2", verifiedAt))
	if err != nil {
		t.Fatal(err)
	}
	if !pOtp.OtpVerifiedAt.Equal(verifiedAt) {
		t.Fatalf("otp_verified_at = %v, want %v", pOtp.OtpVerifiedAt, verifiedAt)
	}
}

func TestVerifyRejectsUntrustedTokens(t *testing.T) {
	iss := authtest.NewIssuer("k1")
	forger := authtest.NewIssuer("k1") // same key id, different key
	v := iss.Verifier()
	good := iss.Account("a")
	parts := strings.Split(good, ".")
	tests := map[string]string{
		"empty":            "",
		"garbage":          "not-a-jwt",
		"expired":          iss.Mint("a", "ACCOUNT", "ACCOUNT", -time.Minute),
		"forged":           forger.Account("a"),
		"tampered claim":   parts[0] + "." + strings.Replace(parts[1], parts[1][:4], "AAAA", 1) + "." + parts[2],
		"unsigned":         parts[0] + "." + parts[1] + ".",
		"unknown level":    iss.Mint("a", "ACCOUNT", "ROOT", 0),
		"guest level":      iss.Mint("g_x", "GUEST", "GUEST", 0),
		"guest actor type": iss.Mint("g_x", "GUEST", "ACCOUNT", 0),
		"no subject":       iss.Mint("", "ACCOUNT", "ACCOUNT", 0),
		"unknown key id":   authtest.NewIssuer("other").Account("a"),
	}
	for name, tok := range tests {
		t.Run(name, func(t *testing.T) {
			_, err := v.Verify(context.Background(), tok)
			if !errors.Is(err, auth.ErrUnauthenticated) {
				t.Fatalf("err = %v, want ErrUnauthenticated", err)
			}
		})
	}
}

func TestVerifyRejectsTheNoneAlgorithm(t *testing.T) {
	iss := authtest.NewIssuer("k1")
	// header {"alg":"none","kid":"k1"} with a valid payload
	header := "eyJhbGciOiJub25lIiwia2lkIjoiazEifQ"
	payload := strings.Split(iss.Account("a"), ".")[1]
	if _, err := iss.Verifier().Verify(context.Background(), header+"."+payload+"."); !errors.Is(err, auth.ErrUnauthenticated) {
		t.Fatalf("alg none accepted: %v", err)
	}
}

func TestJWKSClientPicksUpRotationAndRetirement(t *testing.T) {
	old := authtest.NewIssuer("k-old")
	srv := authtest.NewJWKSServer(old)
	defer srv.Close()
	client := auth.NewJWKSClient(srv.JWKSURL())
	client.MinRefresh = 0
	v := auth.NewVerifier(client, "votee-identity", "votee")
	ctx := context.Background()

	if _, err := v.Verify(ctx, old.Account("a")); err != nil {
		t.Fatalf("old key: %v", err)
	}
	fetches := srv.Requests()
	if _, err := v.Verify(ctx, old.Account("b")); err != nil || srv.Requests() != fetches {
		t.Fatalf("a cached key must not hit identity-service again (err %v, requests %d -> %d)", err, fetches, srv.Requests())
	}

	// rotation: a token under a new key id triggers one refresh, and then verifies without a restart
	next := authtest.NewIssuer("k-new")
	srv.Publish(next)
	if _, err := v.Verify(ctx, next.Account("c")); err != nil {
		t.Fatalf("rotated key: %v", err)
	}
	if _, err := v.Verify(ctx, old.Account("d")); err != nil {
		t.Fatalf("a retired key stays valid while it is published: %v", err)
	}

	// retirement: once the key leaves the JWKS and the cache is refreshed, its tokens stop verifying
	srv.Retire("k-old")
	client.TTL = 0
	deadline := time.Now().Add(5 * time.Second)
	for { // the first token after the TTL starts the refresh and is still answered from the cache
		_, err := v.Verify(ctx, old.Account("e"))
		if errors.Is(err, auth.ErrUnauthenticated) {
			break
		}
		if err != nil || time.Now().After(deadline) {
			t.Fatalf("a dropped key must be refused once the keys are re-read: %v", err)
		}
		time.Sleep(5 * time.Millisecond)
	}
	if _, err := v.Verify(ctx, next.Account("f")); err != nil {
		t.Fatalf("new key after retirement: %v", err)
	}
}

// A rotation must be picked up even when the keys were read only moments before: a freshly started verifier
// reads the keys on its first token, and the very next token may already be signed by a rotated key.
func TestJWKSClientAcceptsARotatedKeyRightAfterTheFirstRead(t *testing.T) {
	old := authtest.NewIssuer("k-old")
	srv := authtest.NewJWKSServer(old)
	defer srv.Close()
	client := auth.NewJWKSClient(srv.JWKSURL()) // production refresh floor
	v := auth.NewVerifier(client, "votee-identity", "votee")
	ctx := context.Background()

	if _, err := v.Verify(ctx, old.Account("a")); err != nil {
		t.Fatalf("first read: %v", err)
	}
	next := authtest.NewIssuer("k-new")
	srv.Publish(next)
	if _, err := v.Verify(ctx, next.Account("b")); err != nil {
		t.Fatalf("a key rotated in right after the first read must be accepted: %v", err)
	}
}

// Unknown key ids are rate limited so that forged tokens cannot turn every request into a call to identity-service.
func TestJWKSClientReadsAtMostOnceForUnknownKeyIDs(t *testing.T) {
	known := authtest.NewIssuer("k1")
	srv := authtest.NewJWKSServer(known)
	defer srv.Close()
	client := auth.NewJWKSClient(srv.JWKSURL())
	v := auth.NewVerifier(client, "votee-identity", "votee")
	ctx := context.Background()

	if _, err := v.Verify(ctx, known.Account("a")); err != nil {
		t.Fatal(err)
	}
	before := srv.Requests()
	for i := 0; i < 20; i++ {
		if _, err := v.Verify(ctx, authtest.NewIssuer("forged").Account("x")); !errors.Is(err, auth.ErrUnauthenticated) {
			t.Fatalf("forged token: %v", err)
		}
	}
	if reads := srv.Requests() - before; reads != 1 {
		t.Fatalf("20 unknown key ids caused %d reads of the JWKS, want 1", reads)
	}
}

func TestJWKSClientKeepsKeysWhenIdentityIsDown(t *testing.T) {
	iss := authtest.NewIssuer("k1")
	srv := authtest.NewJWKSServer(iss)
	client := auth.NewJWKSClient(srv.JWKSURL())
	client.TTL = 0
	v := auth.NewVerifier(client, "votee-identity", "votee")
	if _, err := v.Verify(context.Background(), iss.Account("a")); err != nil {
		t.Fatal(err)
	}
	srv.Close() // identity-service goes away
	if _, err := v.Verify(context.Background(), iss.Account("b")); err != nil {
		t.Fatalf("verification must keep working from the cached keys: %v", err)
	}
}

// identity-service accepting connections but never answering must not slow down tokens whose key is cached.
func TestJWKSClientServesCachedKeysWhileIdentityHangs(t *testing.T) {
	iss := authtest.NewIssuer("k1")
	good := authtest.NewJWKSServer(iss)
	defer good.Close()
	client := auth.NewJWKSClient(good.JWKSURL())
	v := auth.NewVerifier(client, "votee-identity", "votee")
	if _, err := v.Verify(context.Background(), iss.Account("a")); err != nil {
		t.Fatal(err)
	}

	release := make(chan struct{})
	var reads atomic.Int32
	hung := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		reads.Add(1)
		<-release
	}))
	defer hung.Close()
	defer close(release)
	client.URL, client.TTL, client.MinRefresh = hung.URL, 0, 0

	start := time.Now()
	var wg sync.WaitGroup
	for range 20 {
		wg.Go(func() {
			if _, err := v.Verify(context.Background(), iss.Account("b")); err != nil {
				t.Errorf("cached key: %v", err)
			}
		})
	}
	wg.Wait()
	if took := time.Since(start); took > time.Second {
		t.Fatalf("20 tokens under a cached key took %s while identity-service hung", took)
	}

	// An unknown key does wait for the read, but no longer than its own request.
	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Millisecond)
	defer cancel()
	if _, err := v.Verify(ctx, authtest.NewIssuer("k2").Account("c")); err == nil {
		t.Fatal("a token under an unknown key was accepted")
	}
	if n := reads.Load(); n > 1 {
		t.Fatalf("%d reads ran at the same time, want 1", n)
	}
}

func TestParseJWKSIgnoresMalformedKeys(t *testing.T) {
	keys, err := auth.ParseJWKS([]byte(`{"keys":[{"kty":"EC","kid":"e"},{"kty":"RSA","kid":"","n":"AQAB","e":"AQAB"},{"kty":"RSA","kid":"bad","n":"!!","e":"AQAB"}]}`))
	if err != nil || len(keys) != 0 {
		t.Fatalf("keys %v err %v", keys, err)
	}
}
