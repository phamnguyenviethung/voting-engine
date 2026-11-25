// Package pow issues and verifies self-hosted proof-of-work challenges (ADR-0018). A client asks for a challenge,
// searches for a nonce whose SHA-256 has enough leading zero bits, and sends both with its request. Challenges are
// stateless (signed with an HMAC and an expiry); a replay guard makes each one usable once.
//
// Proof of work makes a flood cost CPU per request. It does not stop an attacker with servers to spare, which is why
// it is asked only where risk is higher (hosting networks, busy networks) and why fraud review exists.
package pow

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"math/bits"
	"strconv"
	"strings"
	"time"
)

// Errors of Verify.
var (
	ErrMalformed    = errors.New("malformed proof of work")
	ErrBadSignature = errors.New("challenge was not issued here")
	ErrExpired      = errors.New("challenge expired")
	ErrNotEnough    = errors.New("not enough work")
	ErrReplayed     = errors.New("challenge already used")
)

// Challenge is what a client solves.
type Challenge struct {
	Token      string    `json:"challenge"`
	Difficulty int       `json:"difficulty"` // leading zero bits of sha256(challenge ":" nonce)
	ExpiresAt  time.Time `json:"expires_at"`
}

// ReplayGuard remembers used challenges until they expire. FirstUse is false for a challenge seen before.
type ReplayGuard interface {
	FirstUse(ctx context.Context, id string, until time.Time) (bool, error)
}

// Issuer issues and verifies challenges.
type Issuer struct {
	secret     []byte
	difficulty int
	ttl        time.Duration
	now        func() time.Time
}

// NewIssuer returns an Issuer. difficulty is in bits (each bit doubles the expected work).
func NewIssuer(secret []byte, difficulty int, ttl time.Duration) *Issuer {
	return &Issuer{secret: secret, difficulty: difficulty, ttl: ttl, now: time.Now}
}

const payloadLen = 16 + 8 + 1 // random id, expiry (unix seconds), difficulty

// Issue returns a fresh challenge.
func (i *Issuer) Issue() Challenge {
	p := make([]byte, payloadLen)
	_, _ = rand.Read(p[:16])
	exp := i.now().Add(i.ttl).Truncate(time.Second)
	binary.BigEndian.PutUint64(p[16:24], uint64(exp.Unix()))
	p[24] = byte(i.difficulty)
	token := b64(p) + "." + b64(i.sign(p))
	return Challenge{Token: token, Difficulty: i.difficulty, ExpiresAt: exp.UTC()}
}

// Verify checks a solution and returns the challenge id (for the replay guard) and its expiry.
func (i *Issuer) Verify(token, nonce string) (string, time.Time, error) {
	payloadPart, sigPart, ok := strings.Cut(token, ".")
	if !ok || nonce == "" || len(nonce) > 64 {
		return "", time.Time{}, ErrMalformed
	}
	p, err1 := base64.RawURLEncoding.DecodeString(payloadPart)
	sig, err2 := base64.RawURLEncoding.DecodeString(sigPart)
	if err1 != nil || err2 != nil || len(p) != payloadLen {
		return "", time.Time{}, ErrMalformed
	}
	if !hmac.Equal(sig, i.sign(p)) {
		return "", time.Time{}, ErrBadSignature
	}
	exp := time.Unix(int64(binary.BigEndian.Uint64(p[16:24])), 0)
	if !i.now().Before(exp) {
		return "", time.Time{}, ErrExpired
	}
	if LeadingZeroBits(token, nonce) < int(p[24]) {
		return "", time.Time{}, ErrNotEnough
	}
	return b64(p[:16]), exp, nil
}

// LeadingZeroBits is the work a nonce proves for a token.
func LeadingZeroBits(token, nonce string) int {
	sum := sha256.Sum256([]byte(token + ":" + nonce))
	n := 0
	for _, b := range sum {
		if b != 0 {
			return n + bits.LeadingZeros8(b)
		}
		n += 8
	}
	return n
}

// Solve finds a nonce for a challenge by brute force; for tests and tools. Browsers do the same with WebCrypto.
func Solve(c Challenge) string {
	for n := 0; ; n++ {
		nonce := strconv.Itoa(n)
		if LeadingZeroBits(c.Token, nonce) >= c.Difficulty {
			return nonce
		}
	}
}

func (i *Issuer) sign(p []byte) []byte {
	m := hmac.New(sha256.New, i.secret)
	m.Write(p)
	return m.Sum(nil)
}

func b64(b []byte) string { return base64.RawURLEncoding.EncodeToString(b) }
