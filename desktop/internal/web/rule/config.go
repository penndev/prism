package rule

import (
	"desktop/internal/storage"
	"encoding/json"
	"net/http"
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
	cfg.Domains = dedupeLines(cfg.Domains, domainKey)
	cfg.IPRules = dedupeLines(cfg.IPRules, ipKey)
	writeJSON(w, cfg)
}

// dedupeLines 按 keyOf 去重，同一个键只保留最后一行。
// 返回空字符串的行（注释、空行、解析不了的）原样保留，避免保存时把正在输入的半行删掉。
func dedupeLines(text string, keyOf func(string) string) string {
	lines := strings.Split(text, "\n")
	keys := make([]string, len(lines))
	last := make(map[string]int)
	for i, line := range lines {
		line = strings.TrimRight(line, "\r")
		lines[i] = line
		k := keyOf(line)
		if k == "" {
			continue
		}
		keys[i] = k
		last[k] = i
	}
	kept := make([]string, 0, len(lines))
	for i, line := range lines {
		if keys[i] != "" && last[keys[i]] != i {
			continue
		}
		kept = append(kept, line)
	}
	return strings.Join(kept, "\n")
}

func PutConfig(w http.ResponseWriter, r *http.Request) {
	var cfg storage.RuleConfig
	if err := json.NewDecoder(r.Body).Decode(&cfg); err != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}
	cfg.Domains = dedupeLines(cfg.Domains, domainKey)
	cfg.IPRules = dedupeLines(cfg.IPRules, ipKey)
	if err := storage.DefaultStorage.SetRuleConfig(cfg); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	setDomainMap(cfg.Domains)
	setIPRules(cfg.IPRules)
	writeJSON(w, cfg)
}
