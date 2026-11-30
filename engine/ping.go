package engine

import (
	"net/url"
	"strings"

	"github.com/penndev/prism/pkg"
)

// PingCallback receives one latency result. ms < 0 means failure.
type PingCallback interface {
	OnResult(ms int64)
}

// PingAsync measures HTTP TTFB in milliseconds through proxy (desktop-style URL) on a goroutine
// and calls back. latencyHost is the HTTP target (host or host:port). It returns immediately.
func PingAsync(proxy, latencyHost string, cb PingCallback) {
	go func() {
		host := strings.TrimSpace(latencyHost)
		proxyURL, err := url.Parse(proxy)
		if host == "" || err != nil {
			cb.OnResult(-1)
			return
		}
		duration, err := pkg.Ping(proxyURL, host)
		if err != nil {
			cb.OnResult(-1)
			return
		}
		cb.OnResult(duration.Milliseconds())
	}()
}
