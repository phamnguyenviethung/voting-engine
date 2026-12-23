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
//
// A read never blocks a token whose key is cached: at most one read runs at a time, outside the lock, and only
// tokens that name an unknown key wait for it. A slow identity-service therefore cannot slow down known callers. The
// price is that a key dropped from the JWKS is still accepted until the read after TTL completes.
type JWKSClient struct {
	URL        string
	TTL        time.Duration
	MinRefresh time.Duration
	HTTP       *http.Client

	mu        sync.Mutex
	keys      map[string]*rsa.PublicKey
	fetchedAt time.Time     // last successful read
	triedAt   time.Time     // last read attempt of the TTL path, successful or not
	missAt    time.Time     // last read triggered by an unknown key id
	reading   chan struct{} // closed when the read in progress ends; nil when none runs
	now       func() time.Time
}

// NewJWKSClient returns a client with production defaults (5 minute TTL, 10 second refresh floor).
func NewJWKSClient(url string) *JWKSClient {
	return &JWKSClient{URL: url, TTL: 5 * time.Minute, MinRefresh: 10 * time.Second,
		HTTP: &http.Client{Timeout: 3 * time.Second}, now: time.Now}
}

// Key implements KeySource.
func (c *JWKSClient) Key(ctx context.Context, kid string) (*rsa.PublicKey, bool, error) {
	k, ok, wait := c.lookup(kid)
	if ok {
		return k, true, nil
	}
	if wait != nil {
		select {
		case <-wait:
		case <-ctx.Done():
			return nil, false, ctx.Err()
		}
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.keys == nil {
		return nil, false, fmt.Errorf("verification keys are unavailable")
	}
	k, ok = c.keys[kid]
	return k, ok, nil
}

// lookup answers from the cache and starts a read when one is due. For an unknown key id it returns the read worth
// waiting for, or nil when the refresh floor forbids another one.
func (c *JWKSClient) lookup(kid string) (*rsa.PublicKey, bool, <-chan struct{}) {
	c.mu.Lock()
	defer c.mu.Unlock()
	// Initial read and TTL expiry. A failed read is not repeated on every request while identity-service is down.
	if (c.keys == nil || c.now().Sub(c.fetchedAt) > c.TTL) && c.now().Sub(c.triedAt) >= c.MinRefresh {
		c.triedAt = c.now()
		c.startRead()
	}
	if k, ok := c.keys[kid]; ok {
		return k, true, nil
	}
	// Unknown key id: the key may have been rotated in. Join the read in progress, or start one, but not more often
	// than MinRefresh.
	if c.reading == nil && c.keys != nil && c.now().Sub(c.missAt) >= c.MinRefresh {
		c.missAt = c.now()
		c.startRead()
	}
	return nil, false, c.reading
}

// startRead reads the keys in the background unless a read is already running. The caller holds mu. The read is not
// tied to a request: its result serves every waiting caller, so one that gives up must not cancel it.
func (c *JWKSClient) startRead() {
	if c.reading != nil {
		return
	}
	done := make(chan struct{})
	c.reading = done
	go func() {
		keys := c.fetch()
		c.mu.Lock()
		defer c.mu.Unlock()
		if keys != nil {
			c.keys, c.fetchedAt = keys, c.now()
		}
		c.reading = nil
		close(done)
	}()
}

// fetch returns the published keys, or nil if they cannot be read. HTTP.Timeout bounds the whole call.
func (c *JWKSClient) fetch() map[string]*rsa.PublicKey {
	res, err := c.HTTP.Get(c.URL)
	if err != nil {
		return nil
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil
	}
	body, err := io.ReadAll(io.LimitReader(res.Body, 1<<20))
	if err != nil {
		return nil
	}
	keys, err := ParseJWKS(body)
	if err != nil || len(keys) == 0 {
		return nil
	}
	return keys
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
