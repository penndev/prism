// Package lang 从嵌入的 JSON 提供多语言文案，并通过 Wails 绑定暴露给前端。
package lang

import (
	"desktop/internal"
	"embed"
	"encoding/json"
	"errors"
	"path"
	"strings"
	"sync"
)

const LocaleSystem = "system"

// Resolve 把设置里的语言偏好收成实际文案包 id。
// 空值或 system 跟操作系统 UI 语言；中文都落到 zh-CN，其余落到 en。
func Resolve(pref string) string {
	pref = strings.TrimSpace(pref)
	if pref != "" && !strings.EqualFold(pref, LocaleSystem) {
		return pref
	}
	tag := strings.ToLower(osLanguageTag())
	tag = strings.ReplaceAll(tag, "_", "-")
	if i := strings.IndexAny(tag, ".@"); i >= 0 {
		tag = tag[:i]
	}
	if strings.HasPrefix(tag, "zh") {
		return "zh-CN"
	}
	return "en"
}

//go:embed locales/*.json
var localeFS embed.FS

// Lang 绑定服务：文案来自 locales 目录下的 JSON。bundles 加载后不再改动，只有 locale 需要加锁。
type Lang struct {
	mu      sync.RWMutex
	locale  string
	bundles map[string]map[string]string
}

var DefaultLang *Lang

// New 加载全部嵌入的语言 JSON。
func New() (*Lang, error) {
	bundles := make(map[string]map[string]string)
	entries, err := localeFS.ReadDir("locales")
	if err != nil {
		return nil, err
	}
	for _, e := range entries {
		data, err := localeFS.ReadFile(path.Join("locales", e.Name()))
		if err != nil {
			return nil, err
		}
		var m map[string]string
		if err := json.Unmarshal(data, &m); err != nil {
			return nil, err
		}
		bundles[strings.TrimSuffix(e.Name(), ".json")] = m
	}
	return &Lang{locale: Resolve(LocaleSystem), bundles: bundles}, nil
}

// SetLocale 切换语言并向前端派发 localeChanged 事件。
func (l *Lang) SetLocale(locale string) error {
	locale = Resolve(locale)
	if _, ok := l.bundles[locale]; !ok {
		return errors.New("locale not found: " + locale)
	}
	l.mu.Lock()
	changed := l.locale != locale
	l.locale = locale
	l.mu.Unlock()
	if changed {
		internal.App.Event.Emit(internal.AppConfig.EventNameLocaleChanged, locale)
	}
	return nil
}

// T 按当前语言翻译 key；缺失时返回 key。
func (l *Lang) T(key string) string {
	l.mu.RLock()
	defer l.mu.RUnlock()
	if v, ok := l.bundles[l.locale][key]; ok {
		return v
	}
	return key
}

// Bundle 返回指定语言的完整键值表（用于前端一次性注入）；未知语言返回空 map。
func (l *Lang) Bundle(locale string) map[string]string {
	if m, ok := l.bundles[Resolve(locale)]; ok {
		return m
	}
	return map[string]string{}
}
