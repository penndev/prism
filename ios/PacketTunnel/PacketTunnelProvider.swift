import Darwin
import Network
import NetworkExtension

class PacketTunnelProvider: NEPacketTunnelProvider {
    private var reading = false
    private var handler: TunnelHandler?
    private var pathMonitor: NWPathMonitor?
    private var physicalInterface: String?

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        let proto = protocolConfiguration as? NETunnelProviderProtocol
        let proxy = proto?.providerConfiguration?["proxy"] as? String ?? ""
        // 在隧道设置生效前读：之后系统 DNS 就是隧道自己的地址，扩展的查询不进隧道，会不通。
        // 不由 App 读好传进来：切换节点时 App 读的那一刻旧隧道还在。
        let upstream = String(cString: prismSystemDnsIpv4())
        if proxy.isEmpty {
            TunnelBridge.setError("Could not create the VPN interface")
            completionHandler(tunnelError("Could not create the VPN interface"))
            return
        }

        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        settings.mtu = 1500
        let ipv4 = NEIPv4Settings(addresses: ["172.19.0.1"], subnetMasks: ["255.255.255.255"])
        ipv4.includedRoutes = [NEIPv4Route.default()]
        settings.ipv4Settings = ipv4
        // 把 IPv6 默认路由也收进隧道，否则系统会继续用局域网的 IPv6 DNS，查询进不了引擎。
        let ipv6 = NEIPv6Settings(addresses: ["fd19::1"], networkPrefixLengths: [NSNumber(value: 128)])
        ipv6.includedRoutes = [NEIPv6Route.default()]
        settings.ipv6Settings = ipv6
        // 8.8.8.8 会被系统升级成加密 DNS，不走 UDP/53。这里用只在隧道里可达的地址，并强制明文。
        let dns = NEDNSSettings(servers: ["172.19.0.2", "fdfe:dcba:9876::2"])
        dns.matchDomains = [""]
        dns.matchDomainsNoSearch = true
        settings.dnsSettings = dns

        setTunnelNetworkSettings(settings) { error in
            if error != nil {
                TunnelBridge.setError("Could not create the VPN interface")
                completionHandler(error)
                return
            }
            let handler = TunnelHandler(flow: self.packetFlow)
            self.handler = handler
            let opt = EngineOptions()
            opt.mtu = 1500
            opt.proxy = proxy
            opt.upstream = upstream
            opt.handler = handler
            do {
                try Engine.start(opt)
            } catch {
                TunnelBridge.setError("engine start: \(error.localizedDescription)")
                completionHandler(error)
                return
            }
            handler.ensureDb()
            let shown = upstream.trimmingCharacters(in: .whitespacesAndNewlines)
            TunnelBridge.appendDns("Upstream DNS \(shown.isEmpty ? "8.8.8.8" : shown)")
            self.reading = true
            self.readLoop()
            self.watchNetwork(settings)
            completionHandler(nil)
        }
    }

    /// Wi-Fi 和蜂窝切换后，旧网络的 DNS（比如家里路由器）可能不通。隧道设置生效时读到的是隧道自己的 DNS，
    /// 只能先撤掉设置读出新网络的 DNS 再装回去，这一瞬间的流量会直连。
    /// 用排除 utun 后的物理网卡名判断换网：撤设置、装设置不会改它，不会自己触发自己。
    private func watchNetwork(_ settings: NEPacketTunnelNetworkSettings) {
        let monitor = NWPathMonitor(prohibitedInterfaceTypes: [.other])
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, let name = path.availableInterfaces.first?.name, name != self.physicalInterface else { return }
            let previous = self.physicalInterface
            self.physicalInterface = name
            // 第一次回调是启动时的网络，DNS 已在 startTunnel 里读过
            if previous == nil { return }
            self.setTunnelNetworkSettings(nil) { error in
                if error != nil { return }
                let dns = String(cString: prismSystemDnsIpv4())
                self.setTunnelNetworkSettings(settings) { error in
                    if let error { self.cancelTunnelWithError(error) }
                }
                if dns.isEmpty { return }
                Engine.setUpstream(dns)
                TunnelBridge.appendDns("Upstream DNS \(dns)")
            }
        }
        monitor.start(queue: .main)
        pathMonitor = monitor
    }

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        reading = false
        pathMonitor?.cancel()
        TunnelBridge.setStopReason("\(stopReasonText(reason))(\(reason.rawValue))")
        Engine.stop()
        TunnelBridge.flushTraffic()
        TunnelBridge.flushConnections()
        TunnelBridge.flushDns()
        TunnelBridge.flushStatus()
        handler = nil
        completionHandler()
    }

    private func readLoop() {
        packetFlow.readPackets { [weak self] packets, _ in
            guard let self, self.reading else { return }
            if !packets.isEmpty {
                Engine.writePacket(packetBlob(packets))
            }
            self.readLoop()
        }
    }

    private func tunnelError(_ message: String) -> NSError {
        NSError(domain: "PrismTunnel", code: 1, userInfo: [NSLocalizedDescriptionKey: message])
    }
}

@_silgen_name("prism_system_dns_ipv4")
private func prismSystemDnsIpv4() -> UnsafePointer<CChar>

private func stopReasonText(_ reason: NEProviderStopReason) -> String {
    switch reason {
    case .none: return "none"
    case .userInitiated: return "userInitiated"
    case .providerFailed: return "providerFailed"
    case .noNetworkAvailable: return "noNetworkAvailable"
    case .unrecoverableNetworkChange: return "unrecoverableNetworkChange"
    case .providerDisabled: return "providerDisabled"
    case .authenticationCanceled: return "authenticationCanceled"
    case .configurationFailed: return "configurationFailed"
    case .idleTimeout: return "idleTimeout"
    case .configurationDisabled: return "configurationDisabled"
    case .configurationRemoved: return "configurationRemoved"
    case .superceded: return "superceded"
    case .userLogout: return "userLogout"
    case .userSwitch: return "userSwitch"
    case .connectionFailed: return "connectionFailed"
    case .sleep: return "sleep"
    case .appUpdate: return "appUpdate"
    @unknown default: return "unknown"
    }
}

private func packetBlob(_ packets: [Data]) -> Data {
    var blob = Data()
    var hdr = [UInt8](repeating: 0, count: 4)
    for pkt in packets where !pkt.isEmpty {
        let n = pkt.count
        hdr[0] = UInt8((n >> 24) & 0xff)
        hdr[1] = UInt8((n >> 16) & 0xff)
        hdr[2] = UInt8((n >> 8) & 0xff)
        hdr[3] = UInt8(n & 0xff)
        blob.append(contentsOf: hdr)
        blob.append(pkt)
    }
    return blob
}

/// 解析好的规则。规则行是 "域名或网段[,DIRECT|REJECT|PROXY]"，动作缺省或写错都按代理。
private struct Rules {
    // raw 是地域设置原文，stamp 是规则行文件的修改时间，用来判断要不要重新读。
    var raw: String?
    var draft = RuleDraft()
    let stamp: Date?
    var domains: [String: Int] = [:]
    // IP 段按掩码清零后的字节加掩码长度做 key，查询时按出现过的掩码长度从长到短各查一次，
    // 耗时和规则条数无关，且更具体的网段优先。
    var ipRoutes: [[UInt8]: Int] = [:]
    var ipBits: [Int] = []

    init(stamp: Date?) {
        self.stamp = stamp
        var bits = Set<Int>()
        for line in Prefs.loadRuleLines() {
            let parts = line.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false)
            let head = parts[0].trimmingCharacters(in: .whitespaces)
            if let cidr = parseCIDR(head) {
                ipRoutes[ipKey(cidr.addr, cidr.bits)] = parseAction(parts)
                bits.insert(cidr.bits)
                continue
            }
            let domain = head.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
            if isDomainName(domain) { domains[domain] = parseAction(parts) }
        }
        ipBits = bits.sorted(by: >)
    }

    /// 按域名自身、再逐级父域查，没命中返回 nil。
    func matchDomain(_ name: String) -> Int? {
        var host = name.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        while !host.isEmpty {
            if let route = domains[host] { return route }
            guard let i = host.firstIndex(of: ".") else { return nil }
            host = String(host[host.index(after: i)...])
        }
        return nil
    }

    /// host 不是 IP（是域名）时返回 nil。
    func matchIP(_ host: String) -> Int? {
        guard let addr = parseIP(host) else { return nil }
        for n in ipBits where n <= addr.count * 8 {
            if let route = ipRoutes[ipKey(addr, n)] { return route }
        }
        return nil
    }
}

private func parseAction(_ parts: [Substring]) -> Int {
    switch parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespaces).uppercased() : "" {
    case "DIRECT": return EngineRouteDirect
    case "REJECT": return EngineRouteReject
    default: return EngineRouteProxy
    }
}

private final class TunnelHandler: NSObject, EngineHandlerProtocol {
    private let flow: NEPacketTunnelFlow
    private let dbLock = NSLock()
    private var dbStamp: Date? = .distantPast
    private let rulesLock = NSLock()
    private var cachedRules: Rules?

    init(flow: NEPacketTunnelFlow) {
        self.flow = flow
    }

    /// needFake / route 在多个 Go 线程上并发调用，每次 DNS 查询和连接都要用。
    /// 规则在 App 里改，扩展收不到通知，所以每次比一下设置原文和规则文件的修改时间。
    /// 只改了地域设置时沿用解析好的规则表，几万行规则只在文件变了才重新解析。
    private func currentRules() -> Rules {
        let raw = Prefs().rulesRaw()
        let attrs = try? FileManager.default.attributesOfItem(atPath: Prefs.ruleLinesFile.path)
        let stamp = attrs?[.modificationDate] as? Date
        rulesLock.lock()
        defer { rulesLock.unlock() }
        if let cached = cachedRules, cached.raw == raw, cached.stamp == stamp { return cached }
        var rules = cachedRules.flatMap { $0.stamp == stamp ? $0 : nil } ?? Rules(stamp: stamp)
        rules.raw = raw
        rules.draft = Prefs.decodeRules(raw)
        cachedRules = rules
        return rules
    }

    /// 库文件修改时间变了就重新打开。route 会在多个 Go 线程上并发调用，只让一个去打开。
    /// 打开失败把标记退回，下次连接再试。
    func ensureDb() {
        let attrs = try? FileManager.default.attributesOfItem(atPath: ipregionFile().path)
        let stamp = attrs?[.modificationDate] as? Date
        dbLock.lock()
        guard let stamp, stamp != dbStamp else {
            dbLock.unlock()
            return
        }
        let previous = dbStamp
        dbStamp = stamp
        dbLock.unlock()
        if openIpregionDb() { return }
        dbLock.lock()
        if dbStamp == stamp { dbStamp = previous }
        dbLock.unlock()
    }

    func onStatus(_ line: String?) {
        let line = line ?? ""
        if !line.isEmpty { TunnelBridge.appendStatus(line) }
    }

    func onConnection(_ network: String?, address: String?, err: String?) {
        TunnelBridge.appendConnection("\(network ?? "") \(address ?? ""): \(err ?? "")")
    }

    func onDNS(_ name: String?, qtype: String?, result: String?) {
        let name = name ?? ""
        let qtype = qtype ?? ""
        let result = result ?? ""
        if name.isEmpty && qtype.isEmpty { return }
        var line = "\(name) \(qtype)"
        if !result.isEmpty { line += " \(result)" }
        TunnelBridge.appendDns(line)
    }

    // 任何动作的域名都要回假 IP，Go 才能把连接换回域名交给 route。
    func needFake(_ name: String?) -> Bool {
        currentRules().matchDomain(name ?? "") != nil
    }

    // 依次看域名规则、IP 段规则，都没命中再按地域模式。目标是域名时 IP 段规则不会命中，不为此额外解析域名。
    func route(_ network: String?, address: String?) -> Int {
        let address = address ?? ""
        let rules = currentRules()
        var route = EngineRouteProxy
        let host = (address.lastIndex(of: ":").map { String(address[..<$0]) } ?? address)
            .trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if let r = rules.matchDomain(host) ?? rules.matchIP(host) {
            route = r
        } else {
            let areaIds = rules.draft.selectedAreaIds
            // IP 库打不开时查不到地区，两种选中模式都走代理。
            switch rules.draft.geoMode {
            case geoLocal:
                route = EngineRouteDirect
            case geoBypass:
                ensureDb()
                if EngineIpregionStatus() != nil && inSelectedAreas(ipregionLookupIds(address), areaIds) {
                    route = EngineRouteDirect
                }
            case geoSelected:
                ensureDb()
                if EngineIpregionStatus() != nil && !inSelectedAreas(ipregionLookupIds(address), areaIds) {
                    route = EngineRouteDirect
                }
            default:
                break
            }
        }
        let tag: String
        switch route {
        case EngineRouteDirect: tag = "direct"
        case EngineRouteReject: tag = "reject"
        default: tag = "proxy"
        }
        TunnelBridge.appendConnection("\(tag) \(network ?? "") \(address)")
        return route
    }

    func onProxyRead(_ n: Int64) {
        TunnelBridge.addUpload(n)
    }

    func onProxyWrite(_ n: Int64) {
        TunnelBridge.addDownload(n)
    }

    func writePacket(_ blob: Data?) {
        guard let blob, blob.count >= 4 else { return }
        var packets: [Data] = []
        var protocols: [NSNumber] = []
        blob.withUnsafeBytes { raw in
            let bytes = raw.bindMemory(to: UInt8.self)
            var i = 0
            while i + 4 <= bytes.count {
                let n = (Int(bytes[i]) << 24) | (Int(bytes[i + 1]) << 16) | (Int(bytes[i + 2]) << 8) | Int(bytes[i + 3])
                i += 4
                guard n > 0, i + n <= bytes.count else { return }
                let pkt = Data(bytes[i..<(i + n)])
                let version = bytes[i] >> 4
                packets.append(pkt)
                protocols.append(version == 6 ? NSNumber(value: AF_INET6) : NSNumber(value: AF_INET))
                i += n
            }
        }
        if !packets.isEmpty {
            flow.writePackets(packets, withProtocols: protocols)
        }
    }

    private func inSelectedAreas(_ lookedUp: [Int64], _ ids: Set<Int64>) -> Bool {
        if ids.isEmpty { return false }
        return lookedUp.contains { ids.contains($0) }
    }
}
