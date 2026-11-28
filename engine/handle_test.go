package engine

import (
	"net"
	"testing"
	"time"

	"github.com/miekg/dns"
	"github.com/penndev/prism/fakeip"
)

type dnsLogHook struct {
	name   string
	qtype  string
	result string
}

func (h *dnsLogHook) OnStatus(string)                     {}
func (h *dnsLogHook) OnConnection(string, string, string) {}
func (h *dnsLogHook) OnDNS(name, qtype, result string) {
	h.name = name
	h.qtype = qtype
	h.result = result
}
func (h *dnsLogHook) Route(string, string) int { return RouteDirect }
func (h *dnsLogHook) OnProxyRead(int64)        {}
func (h *dnsLogHook) OnProxyWrite(int64)       {}

type routeHook struct {
	dnsLogHook
	route   int
	address string
}

func (h *routeHook) Route(_, address string) int {
	h.address = address
	return h.route
}

func TestRelayRoutesFakeIPByDomain(t *testing.T) {
	fakeip.SetNeedFake(func(string) bool { return true })
	t.Cleanup(func() { fakeip.SetNeedFake(nil) })

	request := new(dns.Msg)
	request.SetQuestion("example.com.", dns.TypeA)
	query, err := request.Pack()
	if err != nil {
		t.Fatal(err)
	}
	packed, err := fakeip.Answer(query)
	if err != nil {
		t.Fatal(err)
	}
	response := new(dns.Msg)
	if err := response.Unpack(packed); err != nil {
		t.Fatal(err)
	}
	fake := net.JoinHostPort(response.Answer[0].(*dns.A).A.String(), "443")

	for _, tc := range []struct {
		route int
		want  string
	}{
		{RouteProxy, "proxy"},
		{RouteDirect, "direct"},
		{RouteReject, ""},
	} {
		used := ""
		connectAs := func(name string) func(net.Conn, string, string) error {
			return func(conn net.Conn, _, address string) error {
				used = name
				if address != "example.com:443" {
					t.Errorf("%s dialed %q", name, address)
				}
				return conn.Close()
			}
		}
		hook := &routeHook{route: tc.route}
		client, server := net.Pipe()
		if err := Relay(connectAs("proxy"), connectAs("direct"), hook, server, "tcp", fake); err != nil {
			t.Fatal(err)
		}
		_ = client.Close()
		if hook.address != "example.com:443" {
			t.Errorf("route %d: Route got %q", tc.route, hook.address)
		}
		if used != tc.want {
			t.Errorf("route %d: used %q, want %q", tc.route, used, tc.want)
		}
	}
}

func TestRelayRejectsUnknownFakeIP(t *testing.T) {
	dial := func(conn net.Conn, _, address string) error {
		t.Errorf("dialed %q", address)
		return conn.Close()
	}
	hook := &routeHook{route: RouteProxy}
	client, server := net.Pipe()
	defer client.Close()
	if err := Relay(dial, dial, hook, server, "tcp", "198.19.255.254:443"); err == nil {
		t.Fatal("want error")
	}
	if hook.address != "" {
		t.Errorf("Route called with %q", hook.address)
	}
}

func TestRelayDNSLogsSynthesizedAnswer(t *testing.T) {
	fakeip.SetNeedFake(func(string) bool { return true })
	t.Cleanup(func() { fakeip.SetNeedFake(nil) })

	client, server := net.Pipe()
	hook := &dnsLogHook{}
	finished := make(chan struct{})
	go func() {
		relayDNS(hook, server)
		close(finished)
	}()
	defer client.Close()
	if err := client.SetDeadline(time.Now().Add(time.Second)); err != nil {
		t.Fatal(err)
	}

	request := new(dns.Msg)
	request.SetQuestion("example.com.", dns.TypeAAAA)
	query, err := request.Pack()
	if err != nil {
		t.Fatal(err)
	}
	if _, err := client.Write(query); err != nil {
		t.Fatal(err)
	}

	buffer := make([]byte, 4096)
	n, err := client.Read(buffer)
	if err != nil {
		t.Fatal(err)
	}
	response := new(dns.Msg)
	if err := response.Unpack(buffer[:n]); err != nil {
		t.Fatal(err)
	}
	if len(response.Answer) != 1 {
		t.Fatalf("answer count %d", len(response.Answer))
	}
	answer, ok := response.Answer[0].(*dns.AAAA)
	if !ok {
		t.Fatalf("answer type %T", response.Answer[0])
	}
	if hook.name != "example.com" || hook.qtype != "AAAA" || hook.result != answer.AAAA.String() {
		t.Fatalf("DNS log = (%q, %q, %q)", hook.name, hook.qtype, hook.result)
	}

	_ = client.Close()
	select {
	case <-finished:
	case <-time.After(time.Second):
		t.Fatal("DNS relay did not stop after the client closed")
	}
}
