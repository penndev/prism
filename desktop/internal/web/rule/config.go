package rule

import (
	"desktop/internal/storage"
	"encoding/json"
	"net/http"
	"net/netip"
	"strconv"
	"strings"
)

func GetConfig(w http.ResponseWriter, _ *http.Request) {
	cfg, err := storage.DefaultStorage.GetRuleConfig()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	if cfg == nil {
		cfg = &storage.RuleConfig{}
	}
	cfg.Rules = ruleText(cfg)
	writeJSON(w, cfg)
}

// ruleText 返回规则原文。旧配置没有 Rules，把分开存的域名和 IP 接起来。
func ruleText(cfg *storage.RuleConfig) string {
	if cfg.Rules != "" {
		return cfg.Rules
	}
	return strings.Trim(cfg.Domains+"\n"+cfg.IPRules, "\n")
}

// cleanRuleText 整理混在一起的域名和 IP。同一个域名、同一个网段只留最后一行；
// 子域名的最近上级、小网段的最近大网段动作相同时删掉，动作不同的是例外，保留。
// 单个 IP 补上 /32 或 /128。注释和解析不了的行原样保留。
func cleanRuleText(text string) string {
	lines := strings.Split(text, "\n")
	type rule struct {
		domain string
		prefix netip.Prefix
		action int
	}
	rules := make([]rule, len(lines))
	// 存行号加 1，查不到时的零值就表示没有这条规则。
	lastDomain := make(map[string]int)
	lastIP := make(map[netip.Prefix]int)
	for i, line := range lines {
		line = strings.TrimRight(line, "\r")
		lines[i] = line
		head, action, _ := strings.Cut(line, ",")
		rules[i].action = parseAction(action)
		if p, _, ok := parseIPLine(line); ok {
			rules[i].prefix = p
			lastIP[p] = i + 1
			if !strings.Contains(head, "/") {
				lines[i] = strings.TrimSpace(head) + "/" + strconv.Itoa(p.Bits()) + strings.TrimPrefix(line, head)
			}
		} else if d := domainKey(line); d != "" {
			rules[i].domain = d
			lastDomain[d] = i + 1
		}
	}

	kept := make([]string, 0, len(lines))
	for i, r := range rules {
		parent := 0
		switch {
		case r.domain != "":
			if lastDomain[r.domain] != i+1 {
				continue
			}
			for d := r.domain; parent == 0 && strings.Contains(d, "."); {
				_, d, _ = strings.Cut(d, ".")
				parent = lastDomain[d]
			}
		case r.prefix.IsValid():
			if lastIP[r.prefix] != i+1 {
				continue
			}
			for b := r.prefix.Bits() - 1; parent == 0 && b >= 0; b-- {
				p, _ := r.prefix.Addr().Prefix(b)
				parent = lastIP[p]
			}
		}
		if parent != 0 && rules[parent-1].action == r.action {
			continue
		}
		kept = append(kept, lines[i])
	}
	return strings.Join(kept, "\n")
}

func PutConfig(w http.ResponseWriter, r *http.Request) {
	var cfg storage.RuleConfig
	if err := json.NewDecoder(r.Body).Decode(&cfg); err != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}
	// 打字时的自动保存不整理：打到一半的 com、10.0.0.0/1 会把已有规则当成被覆盖删掉。
	if r.URL.Query().Has("clean") {
		cfg.Rules = cleanRuleText(cfg.Rules)
	}
	if err := storage.DefaultStorage.SetRuleConfig(cfg); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	setDomainMap(cfg.Rules)
	setIPRules(cfg.Rules)
	writeJSON(w, cfg)
}
