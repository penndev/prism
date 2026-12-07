package rule

import (
	"testing"

	"github.com/penndev/prism/engine"
)

func TestDedupeDomainText(t *testing.T) {
	in := "Example.com,PROXY\r\nexample.com,direct\n! keep\nbad domain\ngithub.com\n.example.com,REJECT\n"
	got := dedupeLines(in, domainKey)
	want := "! keep\nbad domain\ngithub.com\n.example.com,REJECT\n"
	if got != want {
		t.Fatalf("got %q\nwant %q", got, want)
	}

	setDomainMap(in)
	route, ok := MatchDomain("www.example.com")
	if !ok || route != engine.RouteReject {
		t.Fatalf("example.com: %d %v", route, ok)
	}
	if _, ok := MatchDomain("github.com"); !ok {
		t.Fatal("github.com should match")
	}
	setDomainMap(got)
	if r, ok := MatchDomain("www.example.com"); !ok || r != route {
		t.Fatalf("deduped text changed match: %d %v", r, ok)
	}
}
