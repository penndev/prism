package rule

import (
	"desktop/internal/storage"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/miekg/dns"
	"github.com/penndev/prism/engine"
	"github.com/penndev/prism/fakeip"
)

// domainRoutes 是域名到 engine.RouteXxx 的映射。
var domainRoutes = map[string]int{}
var domainMu sync.RWMutex

// setDomainMap 解析 "域名[,DIRECT|REJECT|PROXY]"，动作缺省或写错都按代理。
func setDomainMap(text string) {
	next := make(map[string]int)
	for _, line := range strings.Split(text, "\n") {
		d, action, _ := strings.Cut(strings.TrimSpace(line), ",")
		d = strings.TrimPrefix(strings.ToLower(strings.TrimSpace(d)), ".")
		if d == "" || strings.HasPrefix(d, "!") {
			continue
		}
		if _, ok := dns.IsDomainName(d); !ok {
			continue
		}
		next[d] = parseAction(action)
	}
	domainMu.Lock()
	domainRoutes = next
	domainMu.Unlock()
}

// parseAction 把规则行逗号后的动作转成 engine.RouteXxx，缺省或写错都按代理。
func parseAction(action string) int {
	switch strings.ToUpper(strings.TrimSpace(action)) {
	case "DIRECT":
		return engine.RouteDirect
	case "REJECT":
		return engine.RouteReject
	default:
		return engine.RouteProxy
	}
}

// MatchDomain 按域名自身、再逐级父域查规则表，返回命中的动作。
func MatchDomain(name string) (int, bool) {
	domainMu.RLock()
	defer domainMu.RUnlock()
	for name != "" {
		if route, ok := domainRoutes[name]; ok {
			return route, true
		}
		_, parent, ok := strings.Cut(name, ".")
		if !ok {
			break
		}
		name = parent
	}
	return 0, false
}

// LoadRules 启动时把存储里的域名规则和 IP 段规则载入内存。
func LoadRules() {
	// 无条件注册：MatchDomain 读的是 domainRoutes，规则页保存时只会更新 domainRoutes。
	// 放在下面的提前 return 之后的话，首次运行（还没存过规则配置）就永远不会注册，
	// 本次运行内加的域名要重启才生效。
	// 任何动作的域名都要回假 IP，Relay 才能把连接换回域名交给 Route。
	fakeip.SetNeedFake(func(name string) bool {
		_, ok := MatchDomain(name)
		return ok
	})

	cfg, err := storage.DefaultStorage.GetRuleConfig()
	if err != nil || cfg == nil {
		return
	}
	setDomainMap(cfg.Domains)
	setIPRules(cfg.IPRules)
}

// FetchText 替规则页拉远程域名列表，浏览器直接跨域拉不到。
func FetchText(w http.ResponseWriter, r *http.Request) {
	var payload struct {
		URL string `json:"url"`
	}
	if err := json.NewDecoder(r.Body).Decode(&payload); err != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}
	addr := strings.TrimSpace(payload.URL)
	u, err := url.Parse(addr)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") {
		http.Error(w, "bad url", http.StatusBadRequest)
		return
	}
	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Get(addr)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20+1))
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	if len(body) > 2<<20 {
		http.Error(w, "too large", http.StatusBadRequest)
		return
	}
	text := strings.TrimSpace(string(body))
	if resp.StatusCode < 200 || resp.StatusCode > 299 || text == "" {
		http.Error(w, "fetch failed", http.StatusBadRequest)
		return
	}
	writeJSON(w, map[string]string{"text": text})
}
