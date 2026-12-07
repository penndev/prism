package rule

import (
	"net/netip"
	"testing"

	"github.com/penndev/prism/engine"
)

func TestMatchIP(t *testing.T) {
	setIPRules("91.108.16.0/22,Proxy\n91.108.17.0/24,direct\n1.1.1.1,REJECT\n2001:b28:f23d::/48\n# comment\nbad/99")
	cases := []struct {
		ip    string
		route int
		ok    bool
	}{
		{"91.108.18.5", engine.RouteProxy, true},
		{"91.108.17.9", engine.RouteDirect, true},
		{"::ffff:91.108.17.9", engine.RouteDirect, true},
		{"1.1.1.1", engine.RouteReject, true},
		{"1.1.1.2", 0, false},
		{"2001:b28:f23d:1::2", engine.RouteProxy, true},
		{"2001:b28:f23e::2", 0, false},
	}
	for _, c := range cases {
		route, ok := MatchIP(netip.MustParseAddr(c.ip))
		if route != c.route || ok != c.ok {
			t.Errorf("%s: got %d %v, want %d %v", c.ip, route, ok, c.route, c.ok)
		}
	}
	if _, ok := MatchIP(netip.Addr{}); ok {
		t.Error("invalid addr should not match")
	}
}

func TestDedupeIPText(t *testing.T) {
	in := "1.1.1.1,PROXY\r\n1.1.1.1/32,REJECT\n10.1.2.3/8,DIRECT\n10.1.0.0/16,DIRECT\n10.0.0.0/8\n2001:DB8::1\n2001:db8::1/128,REJECT\n# comment\nbad/99\n"
	got := dedupeLines(in, ipKey)
	want := "1.1.1.1/32,REJECT\n10.1.0.0/16,DIRECT\n10.0.0.0/8\n2001:db8::1/128,REJECT\n# comment\nbad/99\n"
	if got != want {
		t.Fatalf("got %q\nwant %q", got, want)
	}
	setIPRules(in)
	rej, ok := MatchIP(netip.MustParseAddr("1.1.1.1"))
	if !ok || rej != engine.RouteReject {
		t.Fatalf("1.1.1.1: %d %v", rej, ok)
	}
	dir, ok := MatchIP(netip.MustParseAddr("10.1.2.3"))
	if !ok || dir != engine.RouteDirect {
		t.Fatalf("10.1.2.3: %d %v", dir, ok)
	}
	proxy, ok := MatchIP(netip.MustParseAddr("10.9.9.9"))
	if !ok || proxy != engine.RouteProxy {
		t.Fatalf("10.9.9.9: %d %v", proxy, ok)
	}
	v6, ok := MatchIP(netip.MustParseAddr("2001:db8::1"))
	if !ok || v6 != engine.RouteReject {
		t.Fatalf("v6: %d %v", v6, ok)
	}
	setIPRules(got)
	if r, ok := MatchIP(netip.MustParseAddr("1.1.1.1")); !ok || r != rej {
		t.Fatalf("deduped text changed match: %d %v", r, ok)
	}
}
