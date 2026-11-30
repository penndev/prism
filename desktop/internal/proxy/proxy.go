package proxy

import (
	"desktop/internal"
	"desktop/internal/tun"
	"desktop/internal/web"
	"net/url"
	"strings"
	"sync/atomic"

	"github.com/penndev/prism/proxy"
	"github.com/penndev/prism/transport"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
)

// Proxy 是 Wails 绑定服务。server 用命名字段而不是嵌入：嵌入会把 Close / ListenAndServe 也暴露给前端。
type Proxy struct {
	server proxy.Server

	// 远程代理信息。SetRemote 写，TUN 启动时读。
	remoteURL atomic.Pointer[url.URL]
	// tun用
	dev *tun.Tun
	// tun 模式的 gvisor 协议栈，关 tun 时要一起关掉
	netstack   *stack.Stack
	readBytes  atomic.Int64
	writeBytes atomic.Int64
}

var localHandle = transport.Local()

func (p *Proxy) SetStart(host, user, pass string) {
	internal.App.Event.Emit(
		internal.AppConfig.LogTypeName_STATUS,
		"localServer://"+user+":"+pass+"@"+host,
	)

	// 配置未变化，保持当前服务
	if p.server.Addr == host && p.server.Username == user && p.server.Password == pass {
		return
	}

	p.server.Close()
	// 在起 goroutine 之前赋值：放进 goroutine 里就会和上面那三个比较、
	// 以及 ListenAndServe 里读 Addr 形成竞态。
	p.server.Addr = host
	p.server.Username = user
	p.server.Password = pass
	go func() {
		if err := p.server.ListenAndServe(); err != nil {
			internal.App.Event.Emit(
				internal.AppConfig.LogTypeName_STATUS,
				"p.ListenAndServe error: "+err.Error(),
			)
		}
	}()
}

func (p *Proxy) SetRemote(remote string) error {
	remote = strings.TrimSpace(remote)
	if remote == "" {
		p.remoteURL.Store(nil)
		p.server.HandleConnect = p.handleConnectHook(localHandle)
		internal.App.Event.Emit(internal.AppConfig.LogTypeName_STATUS, "remote local")
		return nil
	}
	remoteURL, err := url.Parse(remote)
	var handle transport.HandleConnect
	if err == nil {
		handle, err = transport.FromURL(remoteURL)
	}
	if err != nil {
		internal.App.Event.Emit(internal.AppConfig.LogTypeName_STATUS, "remote error: "+err.Error())
		return err
	}
	internal.App.Event.Emit(internal.AppConfig.LogTypeName_STATUS, "remote server "+remoteURL.String())
	p.remoteURL.Store(remoteURL)
	p.server.HandleConnect = p.handleConnectHook(handle)
	return nil
}

func (p *Proxy) SetRunning(on bool) error {
	if !on {
		p.closeTunDev()
		return nil
	}
	if err := p.startTunDev(); err != nil {
		internal.App.Event.Emit(internal.AppConfig.LogTypeName_STATUS, err.Error())
		return err
	}
	return nil
}

func (p *Proxy) SetStop() {
	p.closeTunDev()
	p.server.Close()
	internal.App.Event.Emit(
		internal.AppConfig.LogTypeName_STATUS,
		"local server close success",
	)
}

func (p *Proxy) TrafficBytes() (read uint64, write uint64) {
	return uint64(p.readBytes.Load()), uint64(p.writeBytes.Load())
}

func New() *Proxy {
	p := &Proxy{}
	p.server.HandlerFunc = web.Route
	p.server.HandleConnect = p.handleConnectHook(localHandle)
	return p
}
