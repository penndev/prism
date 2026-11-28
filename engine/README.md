# engine

Android、iOS、桌面共用的连接处理。gomobile 只绑这个包：Android 用 `//go:build android`，iOS 用 `//go:build ios`。

| 文件 | 谁能编到 |
| --- | --- |
| `handle.go` `ping.go` `ipregion.go` | 三端 |
| `engine_android.go` | Android。TUN fd，出站 socket 要 `protect` |
| `engine_ios.go` `pktun.go` | iOS。没有 fd，包经 `WritePacket` 进出 |

`Relay` 处理一条连接，顺序固定：

1. UDP/53 交给 fakeip。假 IP 的查询回 `198.18.0.0/15`，其余转到 `upstream`。
2. 目标是假 IP 时换回域名。查不到域名（比如进程重启后映射没了）就报 `OnConnection` 并关掉连接。
3. 问 `Hook.Route`：`RouteProxy` 走代理，`RouteDirect` 直连，`RouteReject` 关掉连接，其它值按代理。直连不计入代理流量。

域名规则写成 `域名[,DIRECT|REJECT|PROXY]`。规则里的域名不论动作都要让 fakeip 回假 IP，`Route` 才拿得到域名。

`Hook` 有 `OnStatus`、`OnConnection`、`OnDNS`、`Route`、`OnProxyRead`、`OnProxyWrite`。日志只传字段，排版由客户端决定。Android / iOS 的 `Handler` 已经包含这些方法，另外的 `Protect` 和 `WritePacket` 只属于各自的隧道。桌面在 `desktop/internal/proxy/proxy_hook.go` 里实现 `Hook`，域名和地域判断留在那里。移动端用这个包的 `SetIpregionDB` / `IpregionStatus` / `AreaTree` / `Lookup` 查 IP 库，域名和地域判断在原生 `Route` 里做。

`Relay` 失败时关连接并返回错误，成功路径不关。桌面本地代理端口在调用处 `defer conn.Close()`。非 DNS 的 UDP 连接 60 秒没有收发就关掉。

重编 AAR 见 [android/engine/README.md](../android/engine/README.md)。重编 xcframework 见 [ios/engine/README.md](../ios/engine/README.md)。
