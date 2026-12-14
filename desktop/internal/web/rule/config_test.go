package rule

import (
	"net/netip"
	"testing"

	"github.com/penndev/prism/engine"
)

func TestCleanRuleText(t *testing.T) {
	in := "" +
		"Example.com\n" +
		"www.example.com\n" +
		"www.example.com,REJECT\n" +
		"cdn.example.com,PROXY\n" +
		"mail.example.com,DIRECT\n" +
		"a.mail.example.com,DIRECT\n" +
		"ads.mail.example.com,PROXY\n" +
		"10.0.0.0/8,DIRECT\n" +
		"10.1.0.0/16,DIRECT\n" +
		"10.1.1.0/24,PROXY\n" +
		"10.1.1.1,DIRECT\n" +
		"10.2.0.0/16,PROXY\n" +
		"2001:db8::/32\n" +
		"2001:db8:1::/48\n" +
		"192.0.2.1\n" +
		" 2001:db8:2::1 , REJECT\n" +
		"# keep\n"
	want := "" +
		"Example.com\n" +
		"www.example.com,REJECT\n" +
		"mail.example.com,DIRECT\n" +
		"ads.mail.example.com,PROXY\n" +
		"10.0.0.0/8,DIRECT\n" +
		"10.1.1.0/24,PROXY\n" +
		"10.1.1.1/32,DIRECT\n" +
		"10.2.0.0/16,PROXY\n" +
		"2001:db8::/32\n" +
		"192.0.2.1/32\n" +
		"2001:db8:2::1/128, REJECT\n" +
		"# keep\n"
	got := cleanRuleText(in)
	if got != want {
		t.Fatalf("got %q\nwant %q", got, want)
	}

	setDomainMap(got)
	setIPRules(got)
	domainCases := []struct {
		name  string
		route int
	}{
		{"www.example.com", engine.RouteReject},
		{"cdn.example.com", engine.RouteProxy},
		{"a.mail.example.com", engine.RouteDirect},
		{"ads.mail.example.com", engine.RouteProxy},
		{"example.com", engine.RouteProxy},
	}
	for _, c := range domainCases {
		route, ok := MatchDomain(c.name)
		if !ok || route != c.route {
			t.Errorf("%s: got %d %v, want %d", c.name, route, ok, c.route)
		}
	}
	if _, ok := MatchDomain("10.1.1.1"); ok {
		t.Error("IP lines should not enter the domain table")
	}
	ipCases := []struct {
		ip    string
		route int
	}{
		{"10.1.2.1", engine.RouteDirect},
		{"10.1.1.1", engine.RouteDirect},
		{"10.1.1.2", engine.RouteProxy},
		{"10.2.0.1", engine.RouteProxy},
		{"2001:db8:1::1", engine.RouteProxy},
	}
	for _, c := range ipCases {
		route, ok := MatchIP(netip.MustParseAddr(c.ip))
		if !ok || route != c.route {
			t.Errorf("%s: got %d %v, want %d", c.ip, route, ok, c.route)
		}
	}
}
