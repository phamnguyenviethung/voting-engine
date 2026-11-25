// Package asn maps client addresses to their autonomous system from an offline database, so voting-api can tell a
// hosting provider's network (where vote farms rent servers) from a consumer ISP without calling anyone (ADR-0018).
//
// The format is the tab-separated ip2asn file of iptoasn.com (public domain): range_start, range_end, as_number,
// country_code, as_description, one range per line, IPv4 and IPv6 mixed.
package asn

import (
	"bufio"
	"fmt"
	"io"
	"net/netip"
	"os"
	"slices"
	"strconv"
	"strings"
)

// Info describes the network of an address.
type Info struct {
	ASN     uint32
	Org     string
	Hosting bool // a cloud or hosting provider rather than an access network
}

type rng struct {
	start, end netip.Addr
	info       Info
}

// DB is an immutable, sorted list of address ranges.
type DB struct {
	ranges []rng
}

// Classifier decides which systems are hosting providers: by number, or by a keyword in the description.
type Classifier struct {
	ASNs     map[uint32]bool
	Keywords []string // lower case
}

// DefaultClassifier knows the largest cloud and hosting providers by name. It is a starting point, not a list to
// rely on: a deployment adds the providers its attackers actually use.
func DefaultClassifier() Classifier {
	return Classifier{Keywords: []string{
		"amazon", "aws", "google-cloud", "googl-2", "microsoft-corp-msn-as-block", "azure", "digitalocean", "ovh",
		"hetzner", "linode", "akamai-linode", "vultr", "choopa", "contabo", "alibaba", "tencent", "oracle", "scaleway",
		"leaseweb", "m247", "datacamp", "hostinger", "kamatera", "upcloud",
	}}
}

func (c Classifier) hosting(asn uint32, desc string) bool {
	if c.ASNs[asn] {
		return true
	}
	d := strings.ToLower(desc)
	for _, k := range c.Keywords {
		if strings.Contains(d, k) {
			return true
		}
	}
	return false
}

// Load reads a database. Ranges of AS 0 ("not routed") are skipped; malformed lines are an error.
func Load(r io.Reader, c Classifier) (*DB, error) {
	db := &DB{}
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	line := 0
	for sc.Scan() {
		line++
		text := strings.TrimSpace(sc.Text())
		if text == "" || strings.HasPrefix(text, "#") {
			continue
		}
		f := strings.Split(text, "\t")
		if len(f) < 5 {
			return nil, fmt.Errorf("asn line %d: want 5 tab-separated fields", line)
		}
		start, err1 := netip.ParseAddr(f[0])
		end, err2 := netip.ParseAddr(f[1])
		n, err3 := strconv.ParseUint(f[2], 10, 32)
		if err1 != nil || err2 != nil || err3 != nil || start.Is4() != end.Is4() || end.Less(start) {
			return nil, fmt.Errorf("asn line %d: malformed range", line)
		}
		if n == 0 {
			continue
		}
		db.ranges = append(db.ranges, rng{start: start, end: end,
			info: Info{ASN: uint32(n), Org: f[4], Hosting: c.hosting(uint32(n), f[4])}})
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}
	slices.SortFunc(db.ranges, func(a, b rng) int { return a.start.Compare(b.start) })
	return db, nil
}

// LoadFile reads a database from a file.
func LoadFile(path string, c Classifier) (*DB, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return Load(f, c)
}

// Len is the number of routed ranges.
func (d *DB) Len() int { return len(d.ranges) }

// Lookup returns the system announcing addr; false if none does.
func (d *DB) Lookup(addr netip.Addr) (Info, bool) {
	if d == nil || !addr.IsValid() {
		return Info{}, false
	}
	addr = addr.Unmap()
	// The last range starting at or before addr is the only candidate (ranges do not overlap).
	i, found := slices.BinarySearchFunc(d.ranges, addr, func(r rng, a netip.Addr) int { return r.start.Compare(a) })
	if !found {
		i--
	}
	if i < 0 {
		return Info{}, false
	}
	r := d.ranges[i]
	if r.start.Is4() != addr.Is4() || r.end.Less(addr) {
		return Info{}, false
	}
	return r.info, true
}
