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
	router.HandleFunc("GET /api/app-config", handleAppConfig)
	router.HandleFunc("GET /logo.png", handleLogo)
	// 规则管理
	router.Handle("GET /rule/", http.StripPrefix("/rule/", rule.Static()))
	router.HandleFunc("GET /rule/api/config", rule.GetConfig)
	router.HandleFunc("PUT /rule/api/config", rule.PutConfig)
	router.HandleFunc("GET /rule/api/areas", rule.GetAreas)
	router.HandleFunc("GET /rule/api/db", rule.GetDB)
	router.HandleFunc("DELETE /rule/api/db", rule.DeleteDB)
	router.HandleFunc("POST /rule/api/db/download", rule.DownloadDB)
	router.HandleFunc("POST /rule/api/db/upload", rule.UploadDB)
	router.HandleFunc("POST /rule/api/fetch", rule.FetchText)
	return router
}
