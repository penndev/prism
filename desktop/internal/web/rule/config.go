package rule

import (
	"desktop/internal/storage"
	"encoding/json"
	"net/http"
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
	writeJSON(w, cfg)
}

func PutConfig(w http.ResponseWriter, r *http.Request) {
	var cfg storage.RuleConfig
	if err := json.NewDecoder(r.Body).Decode(&cfg); err != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}
	if err := storage.DefaultStorage.SetRuleConfig(cfg); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	setDomainMap(cfg.Domains)
	setIPRules(cfg.IPRules)
	w.WriteHeader(http.StatusNoContent)
}
