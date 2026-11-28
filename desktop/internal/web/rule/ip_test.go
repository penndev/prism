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
