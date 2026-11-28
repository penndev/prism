package web

import (
	"desktop/internal/web/rule"
	"net/http"
)

// 路由表与内嵌文件服务器只需建一次，不要每个请求重建。
var router = newRouter()

func Route(w http.ResponseWriter, r *http.Request) {
	router.ServeHTTP(w, r)
}

func newRouter() *http.ServeMux {
	router := http.NewServeMux()
	router.HandleFunc("/", handleRoot)
	router.HandleFunc("/api/app-config", handleAppConfig)
	router.Handle("/common/", http.StripPrefix("/common/", handleCommonFileServer()))
	router.HandleFunc("/logo.png", handleLogo)
	// 规则管理
	router.HandleFunc("/rule", rule.HandleRuleRedirect)
	router.Handle("/rule/", http.StripPrefix("/rule/", rule.HandleRuleFileServer()))
	router.HandleFunc("/rule/api/config", rule.HandleRuleConfig)
	router.HandleFunc("/rule/api/areas", rule.HandleRuleAreas)
	router.HandleFunc("/rule/api/db", rule.HandleRuleDB)
	router.HandleFunc("/rule/api/db/download", rule.HandleRuleDBDownload)
	router.HandleFunc("/rule/api/db/upload", rule.HandleRuleDBUpload)
	router.HandleFunc("/rule/api/fetch", rule.HandleRuleFetchText)
	return router
}
