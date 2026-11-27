// Package authtest mints access tokens signed by a throwaway key and serves the matching JWKS,
// so tests can exercise the real verification path.
package authtest

import (
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"math/big"
	"net/http"
	"net/http/httptest"
	"sync"
	"time"

	"github.com/golang-jwt/jwt/v5"
	"github.com/google/uuid"

	"github.com/votee/voting-service/internal/auth"
)

// Issuer holds a signing key and can mint tokens for it.
type Issuer struct {
	KID string
	Key *rsa.PrivateKey
}

// NewIssuer generates a key with the given key id.
func NewIssuer(kid string) *Issuer {
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		panic(err)
	}
	return &Issuer{KID: kid, Key: key}
}

// Keys returns the verification keys (public half only) for auth.StaticKeys.
func (i *Issuer) Keys() auth.StaticKeys { return auth.StaticKeys{i.KID: &i.Key.PublicKey} }

// Verifier returns a verifier that trusts only this issuer's key.
func (i *Issuer) Verifier() *auth.Verifier {
	return auth.NewVerifier(i.Keys(), "votee-identity", "votee")
}

// Mint signs a token. Zero ttl means ten minutes; negative ttl mints an already expired token.
func (i *Issuer) Mint(subject, actorType, level string, ttl time.Duration) string {
	return i.MintWith(subject, actorType, level, ttl, nil)
}

// MintWith signs a token with extra claims (roles, acct_created_at, ...) that override the defaults.
func (i *Issuer) MintWith(subject, actorType, level string, ttl time.Duration, extra map[string]any) string {
	if ttl == 0 {
		ttl = 10 * time.Minute
	}
	now := time.Now()
	claims := jwt.MapClaims{
		"iss": "votee-identity", "aud": []string{"votee"}, "sub": subject, "jti": uuid.NewString(),
		"iat": now.Unix(), "exp": now.Add(ttl).Unix(),
		"actor_type": actorType, "identity_level": level, "roles": []string{},
	}
	for k, v := range extra {
		claims[k] = v
	}
	tok := jwt.NewWithClaims(jwt.SigningMethodRS256, claims)
	tok.Header["kid"] = i.KID
	s, err := tok.SignedString(i.Key)
	if err != nil {
		panic(err)
	}
	return s
}

// Account mints a token for an account at level ACCOUNT.
func (i *Issuer) Account(subject string) string { return i.Mint(subject, "ACCOUNT", "ACCOUNT", 0) }

// Verified mints a token for an account at level VERIFIED_ACCOUNT.
func (i *Issuer) Verified(subject string) string {
	return i.Mint(subject, "ACCOUNT", "VERIFIED_ACCOUNT", 0)
}

// AccountCreated mints an account token whose account registered at createdAt.
func (i *Issuer) AccountCreated(subject string, createdAt time.Time) string {
	return i.MintWith(subject, "ACCOUNT", "ACCOUNT", 0, map[string]any{"acct_created_at": createdAt.Unix()})
}

// OtpVerified mints an account token carrying an otp_verified_at timestamp.
func (i *Issuer) OtpVerified(subject string, verifiedAt time.Time) string {
	return i.MintWith(subject, "ACCOUNT", "ACCOUNT", 0, map[string]any{"otp_verified_at": verifiedAt.Unix()})
}

// WithRoles mints an account token carrying roles (ADMIN, AUDITOR).
func (i *Issuer) WithRoles(subject string, roles ...string) string {
	return i.MintWith(subject, "ACCOUNT", "ACCOUNT", 0, map[string]any{"roles": roles})
}

// JWKSServer serves a mutable key set at /.well-known/jwks.json, like identity-service.
type JWKSServer struct {
	*httptest.Server
	mu   sync.Mutex
	keys []*Issuer
	hits int
}

// NewJWKSServer publishes the given issuers' public keys.
func NewJWKSServer(issuers ...*Issuer) *JWKSServer {
	s := &JWKSServer{keys: issuers}
	s.Server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.hits++
		var keys []map[string]string
		for _, k := range s.keys {
			keys = append(keys, map[string]string{
				"kty": "RSA", "kid": k.KID, "use": "sig", "alg": "RS256",
				"n": base64.RawURLEncoding.EncodeToString(k.Key.N.Bytes()),
				"e": base64.RawURLEncoding.EncodeToString(big.NewInt(int64(k.Key.E)).Bytes()),
			})
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{"keys": keys})
	}))
	return s
}

// URL of the JWKS document.
func (s *JWKSServer) JWKSURL() string { return s.Server.URL + "/.well-known/jwks.json" }

// Publish adds a key to the set (a rotation).
func (s *JWKSServer) Publish(i *Issuer) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.keys = append(s.keys, i)
}

// Retire removes a key from the set.
func (s *JWKSServer) Retire(kid string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := s.keys[:0]
	for _, k := range s.keys {
		if k.KID != kid {
			out = append(out, k)
		}
	}
	s.keys = out
}

// Requests returns how many times the JWKS has been fetched.
func (s *JWKSServer) Requests() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.hits
}
