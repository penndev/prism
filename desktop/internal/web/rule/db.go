package rule

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"

	"desktop/internal/ipregion"
	"desktop/internal/lang"
	"desktop/internal/storage"

	"github.com/penndev/prism/engine"
)

const maxDBBytes = 64 << 20

// GetDB 返回当前库的摘要，没有库时是 null。
func GetDB(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, ipregion.Read())
}

func DeleteDB(w http.ResponseWriter, _ *http.Request) {
	if err := ipregion.Remove(); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	replyDBChanged(w)
}

func DownloadDB(w http.ResponseWriter, r *http.Request) {
	var payload struct {
		URL string `json:"url"`
	}
	if err := json.NewDecoder(r.Body).Decode(&payload); err != nil {
		http.Error(w, "invalid json", http.StatusBadRequest)
		return
	}
	u, err := url.Parse(strings.TrimSpace(payload.URL))
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") {
		http.Error(w, lang.DefaultLang.T("rules.db.badURL"), http.StatusBadRequest)
		return
	}
	resp, err := (&http.Client{Timeout: 5 * time.Minute}).Get(u.String())
	if err != nil {
		http.Error(w, fmt.Sprintf("%s: %v", lang.DefaultLang.T("rules.db.downloadFailed"), err), http.StatusBadRequest)
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		http.Error(w, fmt.Sprintf("%s: HTTP %d", lang.DefaultLang.T("rules.db.downloadFailed"), resp.StatusCode), http.StatusBadRequest)
		return
	}
	if err := saveDB(resp.Body); err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	replyDBChanged(w)
}

func UploadDB(w http.ResponseWriter, r *http.Request) {
	file, _, err := r.FormFile("file")
	if err != nil {
		http.Error(w, lang.DefaultLang.T("rules.db.missingFile"), http.StatusBadRequest)
		return
	}
	defer file.Close()
	if err := saveDB(file); err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	replyDBChanged(w)
}

// saveDB 先写到临时文件并校验，通过后才替换正在用的库，坏文件不会顶掉好库。
func saveDB(r io.Reader) error {
	path, err := ipregion.Path()
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	// Replace 成功时 tmp 已被改名，这里删不到东西；其余失败路径都靠它清理。
	defer os.Remove(tmp)
	f, err := os.OpenFile(tmp, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0777)
	if err != nil {
		return err
	}
	n, err := io.Copy(f, io.LimitReader(r, maxDBBytes+1))
	if err := errors.Join(err, f.Close()); err != nil {
		return err
	}
	if n > maxDBBytes {
		return errors.New(lang.DefaultLang.T("rules.db.tooLarge"))
	}
	if err := engine.CheckIpregionDB(tmp); err != nil {
		return fmt.Errorf("%s: %w", lang.DefaultLang.T("rules.db.invalid"), err)
	}
	return ipregion.Replace(tmp)
}

// replyDBChanged 换库或删库后清空地区勾选。选中绕过、选中代理改回全局代理：
// 选中代理在地区被清空、新库又能打开时会整段直连。
func replyDBChanged(w http.ResponseWriter) {
	cfg, err := storage.DefaultStorage.GetRuleConfig()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	next := storage.RuleConfig{GeoMode: storage.GeoGlobal}
	if cfg != nil {
		next = *cfg
		next.AreaIDs = nil
		if next.GeoMode == storage.GeoBypass || next.GeoMode == storage.GeoSelected {
			next.GeoMode = storage.GeoGlobal
		}
	}
	if err := storage.DefaultStorage.SetRuleConfig(next); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	writeJSON(w, ipregion.Read())
}
