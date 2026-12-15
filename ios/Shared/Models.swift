import Foundation

struct ServerItem: Identifiable, Hashable, Codable {
    var id: String
    var host: String
    var remark: String
    var username: String
    var password: String
    var protocolName: String
    var latencyMs: Int?
    var subscriptionId: String?

    var displayName: String { remark.isEmpty ? host : remark }

    init(
        id: String,
        host: String,
        remark: String = "",
        username: String = "",
        password: String = "",
        protocolName: String = "socks5",
        latencyMs: Int? = nil,
        subscriptionId: String? = nil,
    ) {
        self.id = id
        self.host = host
        self.remark = remark
        self.username = username
        self.password = password
        self.protocolName = protocolName
        self.latencyMs = latencyMs
        self.subscriptionId = subscriptionId
    }

    enum CodingKeys: String, CodingKey {
        case id, host, remark, username, password, protocolName = "protocol", latencyMs, subscriptionId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        host = try c.decode(String.self, forKey: .host)
        remark = try c.decodeIfPresent(String.self, forKey: .remark) ?? ""
        username = try c.decodeIfPresent(String.self, forKey: .username) ?? ""
        password = try c.decodeIfPresent(String.self, forKey: .password) ?? ""
        protocolName = try c.decodeIfPresent(String.self, forKey: .protocolName) ?? "socks5"
        latencyMs = try c.decodeIfPresent(Int.self, forKey: .latencyMs)
        let sub = try c.decodeIfPresent(String.self, forKey: .subscriptionId)
        subscriptionId = (sub?.isEmpty == false) ? sub : nil
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(id, forKey: .id)
        try c.encode(host, forKey: .host)
        try c.encode(remark, forKey: .remark)
        try c.encode(username, forKey: .username)
        try c.encode(password, forKey: .password)
        try c.encode(protocolName, forKey: .protocolName)
        try c.encodeIfPresent(latencyMs, forKey: .latencyMs)
        try c.encodeIfPresent(subscriptionId, forKey: .subscriptionId)
    }

    func toProxyURL() -> String {
        let scheme = protocolName.lowercased()
        let userinfo: String
        if username.isEmpty && password.isEmpty {
            userinfo = ""
        } else {
            userinfo = "\(encodeUserinfo(username)):\(encodeUserinfo(password))@"
        }
        return "\(scheme)://\(userinfo)\(host)"
    }
}

enum ThemeMode: String, Codable, CaseIterable {
    case system = "System"
    case light = "Light"
    case dark = "Dark"
}

struct LatencyTestSettings: Codable, Equatable {
    var host: String = "google.com"
    var sortAfterPing: Bool = true
}

let languageSystem = "system"

struct SystemSettings: Codable, Equatable {
    var language: String = languageSystem
    var themeMode: ThemeMode = .system
    var enableLogRecording: Bool = true
}

struct AppSettings: Codable, Equatable {
    var latencyTest: LatencyTestSettings = LatencyTestSettings()
    var system: SystemSettings = SystemSettings()
}

struct AreaUi: Identifiable, Hashable {
    var id: Int64
    var parentId: Int64
    var name: String
    var children: [AreaUi] = []
}

struct Subscription: Codable, Equatable, Identifiable {
    static let defaultId = "default"

    var id: String = defaultId
    var type: String
    var url: String
    var remark: String = ""
}

let geoGlobal = "global"
let geoLocal = "local"
let geoBypass = "bypass"
let geoSelected = "selected"

struct RuleDraft: Equatable {
    var geoMode: String = geoGlobal
    var selectedAreaIds: Set<Int64> = []
    var dbUrl: String = ""
    var lines: [String] = ["google.com"]
}

struct TrafficUi: Equatable {
    var downSpeed: String = "0 B/s"
    var upSpeed: String = "0 B/s"
    var downTotal: String = "0 B"
    var upTotal: String = "0 B"
}

let proxySchemes = ["socks5", "socks5s", "http", "https"]

let hostPattern = try! NSRegularExpression(pattern: #"^(\[[^\]]+]|[^:\[\]]+):\d{1,5}$"#)

func hostMatches(_ host: String) -> Bool {
    let range = NSRange(host.startIndex..., in: host)
    return hostPattern.firstMatch(in: host, range: range) != nil
}

func formatBytes(_ bytes: Int64) -> String {
    if bytes < 1024 { return "\(bytes) B" }
    let units = ["KB", "MB", "GB", "TB"]
    var value = Double(bytes) / 1024
    var index = 0
    while value >= 1024 && index < units.count - 1 {
        value /= 1024
        index += 1
    }
    return String(format: "%.1f %@", value, units[index])
}

func isDomainName(_ value: String) -> Bool {
    let d = value.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
    if d.isEmpty || d.count > 253 { return false }
    let parts = d.split(separator: ".")
    if parts.count < 2 { return false }
    return parts.allSatisfy { part in
        if part.isEmpty || part.count > 63 { return false }
        return part.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" }
    }
}

/// 只解析 IP 字面量，不是 IP 返回 nil。IPv4 映射的 IPv6 地址按 IPv4 返回 4 字节，和 IPv4 规则一起匹配。
func parseIP(_ s: String) -> [UInt8]? {
    var v4 = in_addr()
    if inet_pton(AF_INET, s, &v4) == 1 {
        return withUnsafeBytes(of: &v4) { Array($0) }
    }
    var v6 = in6_addr()
    guard inet_pton(AF_INET6, s, &v6) == 1 else { return nil }
    let b = withUnsafeBytes(of: &v6) { Array($0) }
    if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff {
        return Array(b[12...])
    }
    return b
}

/// "网段"或单个 IP。掩码不是数字、超出地址长度、或多了一个斜杠时返回 nil。
func parseCIDR(_ head: String) -> (addr: [UInt8], bits: Int)? {
    let parts = head.split(separator: "/", omittingEmptySubsequences: false)
    if parts.count > 2 { return nil }
    guard let addr = parseIP(parts[0].trimmingCharacters(in: .whitespaces)) else { return nil }
    let maxBits = addr.count * 8
    if parts.count == 1 { return (addr, maxBits) }
    guard let bits = Int(parts[1].trimmingCharacters(in: .whitespaces)), (0...maxBits).contains(bits) else {
        return nil
    }
    return (addr, bits)
}

/// IP 段规则表的 key：地址按掩码清零后的字节，末尾加掩码长度。
func ipKey(_ addr: [UInt8], _ bits: Int) -> [UInt8] {
    var key = addr.indices.map { i -> UInt8 in
        let keep = min(max(bits - i * 8, 0), 8)
        return addr[i] & UInt8(truncatingIfNeeded: 0xff << (8 - keep))
    }
    key.append(UInt8(bits))
    return key
}

/// 编辑页保存时整理规则。同一个域名或网段只留最后一行；子域名的最近上级、小网段的最近大网段
/// 动作相同时删掉，动作不同的是例外，保留。单个 IP 补上 /32 或 /128。注释和解析不了的行原样保留。
func cleanRuleLines(_ lines: [String]) -> [String] {
    struct Rule {
        var action: String
        var domain: String?
        var addr: [UInt8]?
        var bits = 0
    }
    let rules = lines.map { line -> Rule? in
        let parts = line.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false)
        let head = parts[0].trimmingCharacters(in: .whitespaces)
        let action = parts.count > 1 ? parts[1].trimmingCharacters(in: .whitespaces).uppercased() : ""
        var rule = Rule(action: action == "DIRECT" || action == "REJECT" ? action : "PROXY")
        if let cidr = parseCIDR(head) {
            rule.addr = cidr.addr
            rule.bits = cidr.bits
            return rule
        }
        let domain = head.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
        guard isDomainName(domain) else { return nil }
        rule.domain = domain
        return rule
    }
    var lastDomain: [String: Int] = [:]
    var lastIP: [[UInt8]: Int] = [:]
    for (i, rule) in rules.enumerated() {
        guard let rule else { continue }
        if let addr = rule.addr {
            lastIP[ipKey(addr, rule.bits)] = i
        } else if let domain = rule.domain {
            lastDomain[domain] = i
        }
    }

    var out: [String] = []
    for (i, line) in lines.enumerated() {
        guard let rule = rules[i] else {
            out.append(line)
            continue
        }
        var parent: Int?
        if let addr = rule.addr {
            if lastIP[ipKey(addr, rule.bits)] != i { continue }
            for b in stride(from: rule.bits - 1, through: 0, by: -1) where parent == nil {
                parent = lastIP[ipKey(addr, b)]
            }
        } else if var d = rule.domain {
            if lastDomain[d] != i { continue }
            while parent == nil, let dot = d.firstIndex(of: ".") {
                d = String(d[d.index(after: dot)...])
                parent = lastDomain[d]
            }
        }
        if let parent, rules[parent]?.action == rule.action { continue }
        let head = line.split(separator: ",", maxSplits: 1, omittingEmptySubsequences: false)[0]
        if rule.addr != nil && !head.contains("/") {
            out.append(head.trimmingCharacters(in: .whitespaces) + "/\(rule.bits)" + line[head.endIndex...])
        } else {
            out.append(line)
        }
    }
    return out
}

private func encodeUserinfo(_ value: String) -> String {
    var allowed = CharacterSet.urlUserAllowed
    allowed.remove(charactersIn: "+:")
    return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
}
