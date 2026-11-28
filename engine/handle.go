package engine

import (
	"errors"
	"fmt"
	"net"
	"strings"
	"time"

	"github.com/miekg/dns"
	"github.com/penndev/prism/fakeip"
	"github.com/penndev/prism/pkg"
	"github.com/penndev/prism/transport"
)

const (
	udpIdleTimeout = 60 * time.Second
	dnsTimeout     = 5 * time.Second
)

var (
	fakeIPv4Network = mustParseCIDR(fakeip.FakeIPv4CIDR)
	fakeIPv6Network = mustParseCIDR(fakeip.FakeIPv6CIDR)
)

func mustParseCIDR(cidr string) *net.IPNet {
	_, network, err := net.ParseCIDR(cidr)
	if err != nil {
		panic(err)
	}
	return network
}

// idleConn 在两个方向有数据时都把读超时往后推，空闲到期后 Read 返回超时错误。
type idleTimeoutConn struct {
	net.Conn
}

func (conn *idleTimeoutConn) Read(buffer []byte) (int, error) {
	_ = conn.Conn.SetReadDeadline(time.Now().Add(udpIdleTimeout))
	return conn.Conn.Read(buffer)
}

func (conn *idleTimeoutConn) Write(buffer []byte) (int, error) {
	_ = conn.Conn.SetReadDeadline(time.Now().Add(udpIdleTimeout))
	return conn.Conn.Write(buffer)
}

// Hook.Route 的返回值，各端规则里写错的动作都按 RouteProxy 处理。
// 显式写 int：gomobile 把无类型常量导成 int64，Swift 里就和 Route 返回的 Int 对不上。
const (
	RouteProxy  int = 0
	RouteDirect int = 1
	RouteReject int = 2
)

// Hook 是单条连接的业务回调。Android / iOS 的 Handler 已经包含这些方法。
// 日志只传字段，怎么排版由客户端决定。OnConnection 只在连接失败时调用。
type Hook interface {
	OnStatus(line string)
	OnConnection(network, address, err string)
	OnDNS(name, qtype, result string)
	Route(network, address string) int
	OnProxyRead(n int64)
	OnProxyWrite(n int64)
}

// relayDNS 读 UDP 上的 DNS 查询，交给 fakeip 回答，并把查询结果记到 DNS 日志。
func relayDNS(hook Hook, conn net.Conn) {
	defer conn.Close()
	buffer := make([]byte, 4096)
	_ = conn.SetDeadline(time.Now().Add(dnsTimeout))
	for {
		n, err := conn.Read(buffer)
		if err != nil {
			return
		}
		response, err := fakeip.Answer(buffer[:n])
		request := new(dns.Msg)
		if unpackErr := request.Unpack(buffer[:n]); unpackErr == nil && len(request.Question) > 0 {
			question := request.Question[0]
			name := strings.ToLower(strings.TrimSuffix(strings.TrimSpace(question.Name), "."))
			qtype := dns.Type(question.Qtype).String()
			result := ""
			if err != nil {
				result = err.Error()
			} else {
				answer := new(dns.Msg)
				if unpackErr := answer.Unpack(response); unpackErr != nil {
					result = "invalid"
				} else {
					var records []string
					for _, record := range answer.Answer {
						switch value := record.(type) {
						case *dns.A:
							records = append(records, value.A.String())
						case *dns.AAAA:
							records = append(records, value.AAAA.String())
						case *dns.CNAME:
							if target := strings.TrimSuffix(value.Target, "."); target != "" {
								records = append(records, target)
							}
						default:
							if header := record.Header(); header != nil && header.Rrtype != 0 {
								records = append(records, dns.Type(header.Rrtype).String())
							}
						}
					}
					result = strings.Join(records, ",")
					if result == "" && answer.Rcode != dns.RcodeSuccess {
						result = dns.RcodeToString[answer.Rcode]
					}
					if result == "" {
						result = "Null"
					}
				}
			}
			hook.OnDNS(name, qtype, result)
		}
		if err != nil || len(response) == 0 {
			continue
		}
		if _, err := conn.Write(response); err != nil {
			return
		}
		_ = conn.SetDeadline(time.Now().Add(dnsTimeout))
	}
}

// Relay 处理一条连接：DNS 交给 fakeip，假 IP 换回域名，再按 hook.Route 走代理、直连或拒绝。
// hook 一定非 nil。失败时关掉 conn 并返回错误；成功路径不关 conn。
func Relay(proxyConnect, directConnect transport.HandleConnect, hook Hook, conn net.Conn, network, address string) error {
	defer func() {
		if r := recover(); r != nil {
			hook.OnStatus(fmt.Sprintf("relay panic %s %s: %v", network, address, r))
		}
	}()
	if conn == nil {
		return nil
	}

	if host, port, err := net.SplitHostPort(address); err == nil {
		// DNS 一律本地劫持，由 fakeip 决定返回假 IP 还是转发给上游。
		// 读结束时的 EOF 是正常收尾，不往外传。
		if port == "53" && (network == "udp" || network == "udp4" || network == "udp6") {
			relayDNS(hook, conn)
			return nil
		}
		// 目标是之前发出去的假 IP，换回真实域名，Route 才能按域名规则判断。
		// 查不到说明映射已经没了（比如进程重启后应用还拿着旧缓存），假 IP 本身拨不通，直接拒绝。
		if ip := net.ParseIP(host); ip != nil && (fakeIPv4Network.Contains(ip) || fakeIPv6Network.Contains(ip)) {
			domain, ok := fakeip.Lookup(ip)
			if !ok {
				err := errors.New("unknown fake ip")
				hook.OnConnection(network, address, err.Error())
				_ = conn.Close()
				return err
			}
			address = net.JoinHostPort(domain, port)
		}
	}
	route := hook.Route(network, address)
	if route == RouteReject {
		_ = conn.Close()
		return nil
	}
	// UDP 没有 FIN，不设空闲超时的话 Pipe 两头的 Read 永远不返回，连接和缓冲一直挂着。
	if network == "udp" || network == "udp4" || network == "udp6" {
		conn = &idleTimeoutConn{Conn: conn}
	}

	// 直连不计入代理流量，所以只给代理路径包 WrapConn。
	connect := directConnect
	if route != RouteDirect {
		connect = proxyConnect
		conn = pkg.WrapConn(conn, hook.OnProxyRead, hook.OnProxyWrite)
	}
	if err := connect(conn, network, address); err != nil {
		hook.OnConnection(network, address, err.Error())
		_ = conn.Close()
		return err
	}
	return nil
}
