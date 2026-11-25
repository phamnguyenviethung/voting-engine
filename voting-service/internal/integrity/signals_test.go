package integrity

import "testing"

func TestNetworkKeyGroupsANetworkWithoutKeepingTheAddress(t *testing.T) {
	secret := []byte("s1")
	a, b := NetworkKey(secret, "203.0.113.7"), NetworkKey(secret, "203.0.113.250")
	if a == "" || a != b {
		t.Fatalf("one IPv4 /24 must share a key: %q %q", a, b)
	}
	if NetworkKey(secret, "203.0.114.7") == a {
		t.Fatal("another /24 must get another key")
	}
	if NetworkKey(secret, "::ffff:203.0.113.9") != a {
		t.Fatal("an IPv4-mapped IPv6 address is the IPv4 address")
	}
	v6a, v6b := NetworkKey(secret, "2001:db8:1:2:aaaa::1"), NetworkKey(secret, "2001:db8:1:2:ffff::9")
	if v6a == "" || v6a != v6b || NetworkKey(secret, "2001:db8:1:3::1") == v6a {
		t.Fatal("IPv6 groups by /64")
	}
	if NetworkKey([]byte("s2"), "203.0.113.7") == a {
		t.Fatal("another secret must give unlinkable keys")
	}
	if NetworkKey(nil, "203.0.113.7") != "" || NetworkKey(secret, "not an address") != "" {
		t.Fatal("no secret or no address gives no key")
	}
	if len(a) != 32 || a == "203.0.113.0/24" {
		t.Fatalf("the key must be a hash, got %q", a)
	}
}

func TestUserAgentFamily(t *testing.T) {
	cases := map[string]string{
		"":                       "none",
		"curl/8.5.0":             "curl",
		"python-requests/2.31.0": "script",
		"Go-http-client/1.1":     "script",
		"Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/120.0 Safari/537.36 Edg/120.0":          "edge",
		"Mozilla/5.0 (X11; Linux x86_64; rv:121.0) Gecko/20100101 Firefox/121.0":                         "firefox",
		"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36":           "chrome",
		"Mozilla/5.0 (iPhone; CPU iPhone OS 17_2) AppleWebKit/605.1.15 Version/17.2 Mobile Safari/604.1": "safari",
		"Mozilla/5.0 HeadlessChrome/120.0": "script",
		"SomethingElse/1.0":                "other",
	}
	for ua, want := range cases {
		if got := UserAgentFamily(ua); got != want {
			t.Errorf("%q: %s, want %s", ua, got, want)
		}
	}
}
