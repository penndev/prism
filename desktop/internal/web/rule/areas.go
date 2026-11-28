package rule

import (
	"desktop/internal/ipregion"
	"desktop/internal/lang"
	"net/http"

	"github.com/penndev/prism/engine"
)

func GetAreas(w http.ResponseWriter, _ *http.Request) {
	if err := ipregion.Ensure(); err != nil {
		http.Error(w, lang.DefaultLang.T("rules.db.missing"), http.StatusBadRequest)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_, _ = w.Write([]byte(engine.AreaTree()))
}
