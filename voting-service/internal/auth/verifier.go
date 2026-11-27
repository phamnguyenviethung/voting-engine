// Package auth verifies identity-service access tokens locally.
package auth

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"github.com/votee/voting-service/internal/voting"
)

// ErrUnauthenticated means the token is missing, malformed, expired, tampered with or signed by
// an unknown key. The HTTP layer answers 401.
var ErrUnauthenticated = errors.New("unauthenticated")

// Principal is the verified identity behind a request.
type Principal struct {
	Subject   string
	ActorType string // ACCOUNT
	Level     voting.IdentityLevel
	Roles     []string
	// AccountCreatedAt is when the account registered (claim acct_created_at); zero for an older token.
	AccountCreatedAt time.Time
	// OtpVerifiedAt is when an email OTP was verified for this session (claim otp_verified_at); zero if absent.
	OtpVerifiedAt time.Time
}

// IsAdmin reports whether the principal carries the ADMIN role.
func (p Principal) IsAdmin() bool { return slices.Contains(p.Roles, "ADMIN") }

// CanAudit reports whether the principal may read audit data: an AUDITOR, or an ADMIN.
func (p Principal) CanAudit() bool { return p.IsAdmin() || slices.Contains(p.Roles, "AUDITOR") }

type claims struct {
	jwt.RegisteredClaims
	ActorType string   `json:"actor_type"`
	Level     string   `json:"identity_level"`
	Roles     []string `json:"roles"`
	// AccountCreatedAt is seconds since the epoch, like iat and exp.
	AccountCreatedAt *jwt.NumericDate `json:"acct_created_at,omitempty"`
	// OtpVerifiedAt is seconds since the epoch, emitted on step-up / email OTP verification.
	OtpVerifiedAt *jwt.NumericDate `json:"otp_verified_at,omitempty"`
}

// Verifier checks RS256 access tokens: algorithm, key id, signature, issuer, audience and the
// time window. Nothing in a token is trusted before its signature has been checked.
type Verifier struct {
	keys     KeySource
	issuer   string
	audience string
	leeway   time.Duration
	now      func() time.Time
}

// NewVerifier returns a verifier for tokens issued by issuer for audience.
func NewVerifier(keys KeySource, issuer, audience string) *Verifier {
	return &Verifier{keys: keys, issuer: issuer, audience: audience, leeway: 5 * time.Second, now: time.Now}
}

// Verify returns the principal of a compact JWT.
func (v *Verifier) Verify(ctx context.Context, token string) (Principal, error) {
	if token == "" {
		return Principal{}, fmt.Errorf("%w: empty token", ErrUnauthenticated)
	}
	var c claims
	parsed, err := jwt.ParseWithClaims(token, &c, func(t *jwt.Token) (any, error) {
		kid, _ := t.Header["kid"].(string)
		if kid == "" {
			return nil, errors.New("token has no key id")
		}
		key, ok, err := v.keys.Key(ctx, kid)
		if err != nil {
			return nil, err
		}
		if !ok {
			return nil, errors.New("unknown signing key")
		}
		return key, nil
	},
		jwt.WithValidMethods([]string{jwt.SigningMethodRS256.Alg()}),
		jwt.WithIssuer(v.issuer),
		jwt.WithAudience(v.audience),
		jwt.WithExpirationRequired(),
		jwt.WithLeeway(v.leeway),
		jwt.WithTimeFunc(v.now),
	)
	if err != nil || !parsed.Valid {
		return Principal{}, fmt.Errorf("%w: %v", ErrUnauthenticated, err)
	}
	if c.Subject == "" {
		return Principal{}, fmt.Errorf("%w: token has no subject", ErrUnauthenticated)
	}
	level := voting.IdentityLevel(c.Level)
	if !level.Valid() || c.ActorType != "ACCOUNT" {
		return Principal{}, fmt.Errorf("%w: token has no identity claims", ErrUnauthenticated)
	}
	p := Principal{Subject: c.Subject, ActorType: c.ActorType, Level: level, Roles: c.Roles}
	if c.AccountCreatedAt != nil {
		p.AccountCreatedAt = c.AccountCreatedAt.UTC()
	}
	if c.OtpVerifiedAt != nil {
		p.OtpVerifiedAt = c.OtpVerifiedAt.UTC()
	}
	return p, nil
}
