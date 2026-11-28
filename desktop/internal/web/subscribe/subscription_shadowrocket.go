package subscribe

import (
	"desktop/internal/storage"
	"fmt"
	"net"
	"net/url"
	"strings"
)

func subscriptionParseShadowrocket(text string) ([]storage.ServerEntry, error) {
	lines := strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n")
	servers := make([]storage.ServerEntry, 0, len(lines))
	for _, line := range lines {
		u, err := subscriptionParseNodeURL(line)
		if err != nil {
			continue
		}
		scheme := strings.ToLower(strings.TrimSpace(u.Scheme))
		protocol := ""
		switch scheme {
		case "https":
			protocol = "https"
		case "http":
			protocol = "http"
		case "socks5s", "socks5-tls":
			protocol = "socks5s"
		case "socks5", "socks":
			// Shadowrocket 的 socks5:// 是明文 SOCKS5；带 TLS 的是 socks5s:// 或 socks5-tls://
			protocol = "socks5"
		default:
			continue
		}
		host := strings.TrimSpace(u.Host)
		if host == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(host); err != nil {
			continue
		}
		username, password := "", ""
		if u.User != nil {
			username = u.User.Username()
			password, _ = u.User.Password()
		}
		remark := strings.TrimSpace(u.Fragment)
		if remark == "" {
			remark = host
		}
		servers = append(servers, storage.ServerEntry{
			Host:     host,
			Remark:   remark,
			Username: username,
			Password: password,
			Protocol: protocol,
		})
	}
	if len(servers) == 0 {
		return nil, fmt.Errorf("no https/socks5 nodes found in subscription")
	}
	return servers, nil
}

func subscriptionParseNodeURL(line string) (*url.URL, error) {
	scheme, payload, ok := strings.Cut(strings.TrimSpace(line), "://")
	if !ok {
		return nil, fmt.Errorf("not a node url")
	}
	// 常见写法是 scheme://BASE64#备注，备注不在 base64 里，要先拆出来。
	payload, fragment, hasFragment := strings.Cut(payload, "#")
	if decoded, ok := decodeBase64(payload); ok {
		payload = strings.TrimSpace(decoded)
	}
	rebuilt := scheme + "://" + payload
	if hasFragment {
		rebuilt += "#" + fragment
	}
	return url.Parse(rebuilt)
}
