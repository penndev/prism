package web

import (
	"desktop/build"
	"desktop/internal/lang"
	"desktop/internal/storage"
	"embed"
	"encoding/json"
	"io/fs"
	"net/http"
	"strings"
)

func handleAppConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	st := storage.DefaultStorage
	if st == nil {
		http.Error(w, "storage not initialized", http.StatusInternalServerError)
		return
	}
	settings, err := st.GetSettings()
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
	w.WriteHeader(http.StatusOK)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"language":  language,
		"themeMode": themeMode,
	})
}

func handleRoot(w http.ResponseWriter, _ *http.Request) {
	_, _ = w.Write([]byte("/"))
}

func handleLogo(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "public, max-age=86400")
	_, _ = w.Write(build.Icon)
}

//go:embed all:static/common
var staticCommonFS embed.FS

func handleCommonFileServer() http.Handler {
	sub, err := fs.Sub(staticCommonFS, "static/common")
	if err != nil {
		panic(err)
	}
	return http.FileServer(http.FS(sub))
}
