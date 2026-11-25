// Package integrity reviews accepted votes after the fact (ADR-0017): it records pseudonymous request signals, runs
// detectors that open review cases, and turns an operator's decision into invalidations. Voting Core stays the only
// authority on vote validity: a confirmed case is carried out through the ordinary, audited invalidation.
package integrity

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"net/netip"
	"strings"
)

// NetworkKey reduces a client address to its network (IPv4 /24, IPv6 /64, the unit one subscriber or one rented
// server range controls) and hashes it with a server secret. The key groups votes from one network without storing
// the address; rotating the secret unlinks old keys from new ones. Empty for an unparsable address or no secret.
func NetworkKey(secret []byte, addr string) string {
	if len(secret) == 0 {
		return ""
	}
	ip, err := netip.ParseAddr(strings.TrimSpace(addr))
	if err != nil {
		return ""
	}
	ip = ip.Unmap()
	bits := 64
	if ip.Is4() {
		bits = 24
	}
	prefix, err := ip.Prefix(bits)
	if err != nil {
		return ""
	}
	mac := hmac.New(sha256.New, secret)
	mac.Write([]byte(prefix.String()))
	return hex.EncodeToString(mac.Sum(nil)[:16])
}

// UserAgentFamily reduces a User-Agent header to a family, so signals hold no device detail. Scripts and tools are
// told apart from browsers; a browser string is cheap to forge, so the family is a weak signal only.
func UserAgentFamily(ua string) string {
	s := strings.ToLower(ua)
	switch {
	case s == "":
		return "none"
	case strings.Contains(s, "curl/") || strings.Contains(s, "wget/") || strings.Contains(s, "httpie"):
		return "curl"
	case strings.Contains(s, "python") || strings.Contains(s, "go-http-client") || strings.Contains(s, "okhttp") ||
		strings.Contains(s, "axios") || strings.Contains(s, "node-fetch") || strings.Contains(s, "java/") ||
		strings.Contains(s, "headless"):
		return "script"
	case strings.Contains(s, "edg/"):
		return "edge"
	case strings.Contains(s, "firefox/"):
		return "firefox"
	case strings.Contains(s, "chrome/") || strings.Contains(s, "crios/"):
		return "chrome"
	case strings.Contains(s, "safari/"):
		return "safari"
	}
	return "other"
}
