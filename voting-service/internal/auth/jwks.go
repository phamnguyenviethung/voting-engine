package auth

import (
	"context"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"sync"
	"time"
)

// KeySource provides the RSA public keys access tokens are verified with.
type KeySource interface {
	// Key returns the key with the given id, or false if unknown. A source may refresh its keys
	// before answering a miss (that is how a key rotation is picked up).
	Key(ctx context.Context, kid string) (*rsa.PublicKey, bool, error)
}

// StaticKeys is a fixed set of keys, used in tests.
type StaticKeys map[string]*rsa.PublicKey

// Key implements KeySource.
func (s StaticKeys) Key(_ context.Context, kid string) (*rsa.PublicKey, bool, error) {
	k, ok := s[kid]
	return k, ok, nil
}

// JWKSClient reads identity-service's JWKS over HTTP and caches it. Verification never calls
// identity per request. Keys are re-read after TTL, and also when a token names an unknown key id,
// which is how a rotation reaches this process. Both paths are rate limited by MinRefresh, each with
// its own clock: a refresh that was due anyway never uses up the allowance for a rotation, so a token
// signed by a freshly rotated key is accepted even right after the keys were last read, while
// a flood of unknown key ids still costs at most one read per MinRefresh. If a refresh fails the
// previous keys stay in use.
type JWKSClient struct {
	URL        string
	TTL        time.Duration
	MinRefresh time.Duration
	HTTP       *http.Client

	mu        sync.Mutex
	keys      map[string]*rsa.PublicKey
	fetchedAt time.Time // last successful read
	triedAt   time.Time // last read attempt of the TTL path, successful or not
	missAt    time.Time // last read triggered by an unknown key id
	now       func() time.Time
}

// NewJWKSClient returns a client with production defaults (5 minute TTL, 10 second refresh floor).
func NewJWKSClient(url string) *JWKSClient {
	return &JWKSClient{URL: url, TTL: 5 * time.Minute, MinRefresh: 10 * time.Second,
		HTTP: &http.Client{Timeout: 3 * time.Second}, now: time.Now}
}

// Key implements KeySource.
func (c *JWKSClient) Key(ctx context.Context, kid string) (*rsa.PublicKey, bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	// Initial read and TTL expiry. A failed read is not repeated on every request while identity-service is down.
	readNow := false
	if (c.keys == nil || c.now().Sub(c.fetchedAt) > c.TTL) && c.now().Sub(c.triedAt) >= c.MinRefresh {
		c.fetch(ctx)
		c.triedAt = c.now()
		readNow = true
	}
	if k, ok := c.keys[kid]; ok {
		return k, true, nil
	}
	if c.keys == nil {
		return nil, false, fmt.Errorf("verification keys are unavailable")
	}
	// Unknown key id: the key may have been rotated in. Re-read unless the keys were just read, and not more
	// often than MinRefresh.
	if !readNow && c.now().Sub(c.missAt) >= c.MinRefresh {
		c.fetch(ctx)
		c.missAt = c.now()
	}
	k, ok := c.keys[kid]
	return k, ok, nil
}

func (c *JWKSClient) fetch(ctx context.Context) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.URL, nil)
	if err != nil {
		return
	}
	res, err := c.HTTP.Do(req)
	if err != nil {
		return
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return
	}
	body, err := io.ReadAll(io.LimitReader(res.Body, 1<<20))
	if err != nil {
		return
	}
	keys, err := ParseJWKS(body)
	if err != nil || len(keys) == 0 {
		return
	}
	c.keys, c.fetchedAt = keys, c.now()
}

type jwk struct {
	Kty string `json:"kty"`
	Kid string `json:"kid"`
	N   string `json:"n"`
	E   string `json:"e"`
}

// ParseJWKS decodes the RSA keys of a JWKS document; other key types are ignored.
func ParseJWKS(doc []byte) (map[string]*rsa.PublicKey, error) {
	var set struct {
		Keys []jwk `json:"keys"`
	}
	if err := json.Unmarshal(doc, &set); err != nil {
		return nil, err
	}
	out := make(map[string]*rsa.PublicKey, len(set.Keys))
	for _, k := range set.Keys {
		if k.Kty != "RSA" || k.Kid == "" {
			continue
		}
		n, err1 := base64.RawURLEncoding.DecodeString(k.N)
		e, err2 := base64.RawURLEncoding.DecodeString(k.E)
		if err1 != nil || err2 != nil || len(n) == 0 || len(e) == 0 {
			continue
		}
		out[k.Kid] = &rsa.PublicKey{N: new(big.Int).SetBytes(n), E: int(new(big.Int).SetBytes(e).Int64())}
	}
	return out, nil
}
