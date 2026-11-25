package asn

import (
	"net/netip"
	"strings"
	"testing"
)

func TestLookupClassifiesHostingNetworks(t *testing.T) {
	c := DefaultClassifier()
	c.ASNs = map[uint32]bool{64500: true}
	db, err := LoadFile("testdata/ip2asn-sample.tsv", c)
	if err != nil {
		t.Fatal(err)
	}
	if db.Len() != 6 {
		t.Fatalf("ranges = %d, want 6 (AS 0 is skipped)", db.Len())
	}
	cases := []struct {
		addr    string
		asn     uint32
		hosting bool
		found   bool
	}{
		{"3.5.140.2", 16509, true, true},            // AMAZON by keyword
		{"27.72.1.9", 7552, false, true},            // Viettel: an access network
		{"14.160.0.0", 45899, false, true},          // first address of a range
		{"14.191.255.255", 45899, false, true},      // last address of a range
		{"198.51.100.77", 64500, true, true},        // hosting by number
		{"::ffff:198.51.100.77", 64500, true, true}, // IPv4-mapped
		{"2001:db8::1", 64501, true, true},
		{"203.0.113.5", 0, false, false}, // not routed
		{"9.9.9.9", 0, false, false},     // between ranges
		{"0.0.0.1", 0, false, false},     // before every range
	}
	for _, tc := range cases {
		info, ok := db.Lookup(netip.MustParseAddr(tc.addr))
		if ok != tc.found || info.ASN != tc.asn || info.Hosting != tc.hosting {
			t.Errorf("%s: %+v %v", tc.addr, info, ok)
		}
	}
	var nilDB *DB
	if _, ok := nilDB.Lookup(netip.MustParseAddr("1.0.0.1")); ok {
		t.Fatal("a nil database knows nothing")
	}
	if _, err := Load(strings.NewReader("1.0.0.0\t1.0.0.255\tx\tUS\tBAD\n"), c); err == nil {
		t.Fatal("a malformed line is an error")
	}
}
