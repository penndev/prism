// Package storage 提供 Bolt 持久化及与前端 JSON 字段一致的数据模型。
package storage

import (
	"strings"
)

// Settings 与前端 settings store 持久化 JSON 一致。
type Settings struct {
	Proxy       ProxySettings       `json:"proxy"`
	LatencyTest LatencyTestSettings `json:"latencyTest"`
	System      SystemSettings      `json:"system"`
	// Running 上次是否开着。不放进 Proxy 里，避免前端对 proxy 的深度 watch 把开关当成要重启本地监听。
	Running bool `json:"running"`
}

type ProxySettings struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	Username string `json:"username"`
	Password string `json:"password"`
}

type LatencyTestSettings struct {
	// Host 延迟探测用的 HTTP 目标，形如 host、host:port（默认 80）。
	Host string `json:"host"`
	// SortAfterPing 测速完成后按延迟从低到高排序。
	SortAfterPing bool `json:"sortAfterPing"`
}

type SystemSettings struct {
	Language           string `json:"language"`
	ThemeMode          string `json:"themeMode"`
	StartupOnBoot      bool   `json:"startupOnBoot"`
	EnableLogRecording bool   `json:"enableLogRecording"`
}

// ServerEntry 与前端服务器列表项一致（不含运行时延迟字段）。
// 不去重：同一个节点可以出现在多个订阅里，各存一份。
type ServerEntry struct {
	Host     string `json:"host"`
	Remark   string `json:"remark"`
	Username string `json:"username"`
	Password string `json:"password"`
	Protocol string `json:"protocol"`
	// SubscriptionID 是来源订阅的 ID。手动添加的节点留空。
	SubscriptionID string `json:"subscriptionId,omitempty"`
}

type Subscription struct {
	ID     string `json:"id"`
	Type   string `json:"type"`
	URL    string `json:"url"`
	Remark string `json:"remark"`
}

// NormalizeProtocol maps stored/imported protocol names to socks5 / socks5s / http / https.
func NormalizeProtocol(raw string) string {
	key := strings.ToLower(strings.TrimSpace(raw))
	switch key {
	case "socks5", "http", "https":
		return key
	case "socks5s", "socks5-tls":
		return "socks5s"
	default:
		return "socks5"
	}
}

func normalizeServer(v ServerEntry) ServerEntry {
	v.Protocol = NormalizeProtocol(v.Protocol)
	return v
}

func normalizeServers(servers []ServerEntry) []ServerEntry {
	out := make([]ServerEntry, len(servers))
	for i, s := range servers {
		out[i] = normalizeServer(s)
	}
	return out
}

// RuleConfig 规则配置。
type RuleConfig struct {
	// AreaIDs 要直连的地区。空表示不做地域判断，按 IP 看到的连接都走代理。
	AreaIDs []uint32 `json:"areaIds"`
	// Rules 规则页输入框的原文，域名和 IP 写在一起。空字符串表示这两类规则都不生效。
	Rules string `json:"rules"`
	// Domains、IPRules 是旧版分开存的两段，只在 Rules 为空时读，新保存不再写。
	Domains string `json:"domains"`
	IPRules string `json:"ipRules"`
}

const (
	KeySettings       = "settings"
	KeyServers        = "servers"
	KeyRule           = "rule"
	KeySelectedServer = "selectedServer"
	KeySubscriptions  = "subscriptions"
)
