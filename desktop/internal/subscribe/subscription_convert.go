package subscribe

import (
	"context"
	"desktop/internal/network"
	"desktop/internal/route"
	"desktop/internal/storage"
	"encoding/base64"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"
)

const maxSubscriptionBytes = 2 << 20

// Subscribe 是 Wails 绑定服务。
type Subscribe struct{}

// Convert 拉取订阅并解析成节点列表。
func (*Subscribe) Convert(subURL string, subType string) ([]storage.ServerEntry, error) {
	subType = strings.ToLower(strings.TrimSpace(subType))
	addr := strings.TrimSpace(subURL)
	parsed, err := url.Parse(addr)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") {
		return nil, fmt.Errorf("subscription url must be http or https")
	}
	req, err := http.NewRequest(http.MethodGet, addr, nil)
	if err != nil {
		return nil, fmt.Errorf("fetch subscription failed: %w", err)
	}
	switch subType {
	case "shadowrocket":
		req.Header.Set("User-Agent", "shadowrocket/*")
	case "prism":
		version := strings.TrimSpace(appVersion())
		if version == "" {
			req.Header.Set("User-Agent", "prism/*")
		} else {
			req.Header.Set("User-Agent", "prism/"+version)
		}
	default:
		return nil, fmt.Errorf("unsupported subscription type: %s", subType)
	}
	// 启动之后出口表才有物理网卡。没启动时绑定拨号没有网卡，DNS 会报不可达。
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.DialContext = func(ctx context.Context, networkName, address string) (net.Conn, error) {
		if route.Load() == nil {
			var d net.Dialer
			return d.DialContext(ctx, networkName, address)
		}
		return network.Dialer{}.Dial(networkName, address)
	}
	resp, err := (&http.Client{Timeout: 15 * time.Second, Transport: transport}).Do(req)
	if err != nil {
		return nil, fmt.Errorf("fetch subscription failed: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("subscription response status: %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxSubscriptionBytes+1))
	if err != nil {
		return nil, fmt.Errorf("read subscription failed: %w", err)
	}
	if int64(len(body)) > maxSubscriptionBytes {
		return nil, fmt.Errorf("subscription content too large")
	}
	// 和移动端一致：内容可以是 base64，也可以是明文；明文 JSON 数组按 prism 解析。
	text := strings.TrimSpace(string(body))
	if decoded, ok := decodeBase64(text); ok {
		text = strings.TrimSpace(decoded)
	}
	if text == "" {
		return nil, fmt.Errorf("empty subscription content")
	}
	if subType == "prism" || strings.HasPrefix(text, "[") {
		return subscriptionParsePrism(text)
	}
	return subscriptionParseShadowrocket(text)
}

// decodeBase64 兼容标准/URL 两种字母表、有无填充、中间换行。
func decodeBase64(s string) (string, bool) {
	s = strings.TrimRight(strings.Join(strings.Fields(s), ""), "=")
	if s == "" {
		return "", false
	}
	for _, enc := range []*base64.Encoding{base64.RawStdEncoding, base64.RawURLEncoding} {
		if b, err := enc.DecodeString(s); err == nil {
			return string(b), true
		}
	}
	return "", false
}
