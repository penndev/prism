package web

import (
	"desktop/build"
	"desktop/internal/lang"
	"desktop/internal/storage"
	"encoding/json"
	"net/http"
	"strings"
)

func handleAppConfig(w http.ResponseWriter, _ *http.Request) {
	settings, err := storage.DefaultStorage.GetSettings()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	language := lang.Resolve(lang.LocaleSystem)
	themeMode := "system"
	if settings != nil {
		if v := strings.TrimSpace(settings.System.Language); v != "" {
			language = lang.Resolve(v)
		}
		if v := strings.TrimSpace(settings.System.ThemeMode); v != "" {
			themeMode = strings.ToLower(v)
		}
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(map[string]string{
		"language":  language,
		"themeMode": themeMode,
	})
}

func handleLogo(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "public, max-age=86400")
	_, _ = w.Write(build.Icon)
}
