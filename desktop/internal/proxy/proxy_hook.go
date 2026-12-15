package proxy

import (
	"desktop/internal"
	"desktop/internal/ipregion"
	"desktop/internal/storage"
	"desktop/internal/web/rule"
	"net"
	"net/netip"
	"strings"

	"github.com/penndev/prism/engine"
	"github.com/penndev/prism/transport"
)

type connectHook struct {
	p *Proxy
}

func (h connectHook) OnDNS(name, qtype, result string) {
	line := name + " " + qtype
	if result != "" {
		line += " " + result
	}
	internal.App.Event.Emit(internal.AppConfig.LogTypeName_DNS, line)
}

func (h connectHook) OnStatus(line string) {
	internal.App.Event.Emit(internal.AppConfig.LogTypeName_STATUS, line)
}

func (h connectHook) OnConnection(network, address, err string) {
	internal.App.Event.Emit(internal.AppConfig.LogTypeName_LOG, network+" "+address+": "+err)
}

func (h connectHook) OnProxyRead(n int64) { h.p.readBytes.Add(n) }

func (h connectHook) OnProxyWrite(n int64) { h.p.writeBytes.Add(n) }

// Route 依次看域名规则、IP 段规则，都没命中再按地域模式。
func (h connectHook) Route(network, address string) int {
	route := engine.RouteProxy
	host, _, _ := net.SplitHostPort(address)
	// 目标是域名时 ip 无效，IP 段规则不会命中；不为此额外解析域名。
	ip, _ := netip.ParseAddr(host)
	if r, ok := rule.MatchDomain(strings.ToLower(host)); ok {
		route = r
	} else if r, ok := rule.MatchIP(ip); ok {
		route = r
	} else {
		cfg := storage.DefaultStorage.CachedRuleConfig()
		mode := cfg.GeoMode
		looked, inArea := false, false
		if mode == storage.GeoBypass || mode == storage.GeoSelected {
			if ipregion.Ensure() == nil {
				looked = true
				inArea = ipregion.Contains(address, cfg.AreaIDs)
			}
		}
		if storage.GeoDirect(mode, looked, inArea) {
			route = engine.RouteDirect
		}
	}
	action := "proxy"
	switch route {
	case engine.RouteDirect:
		action = "direct"
	case engine.RouteReject:
		action = "reject"
	}
	internal.App.Event.Emit(internal.AppConfig.LogTypeName_LOG, action+" -> "+network+" "+address)
	return route
}

func (p *Proxy) handleConnectHook(handle transport.HandleConnect) transport.HandleConnect {
	h := connectHook{p: p}
	return func(conn net.Conn, network, address string) error {
		// 本地代理端口靠这里收尾。Relay 只在失败时关 conn，成功路径不关。
		defer conn.Close()
		return engine.Relay(handle, localHandle, h, conn, network, address)
	}
}
