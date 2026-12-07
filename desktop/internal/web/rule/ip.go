package rule

import (
	"net/netip"
	"slices"
	"strings"
	"sync/atomic"
)

// ipTable 是 IP 段规则。网段规整后直接做 map 的 key，查询时按出现过的掩码长度
// 从长到短各查一次，所以耗时只和掩码长度种类有关，和规则条数无关，且更具体的网段优先。
type ipTable struct {
	routes map[netip.Prefix]int
	bits   []int
}

var ipRules atomic.Pointer[ipTable]

// parseIPLine 解析 "网段[,动作]"。不带掩码的单个 IP 按全长掩码，再去掉主机位。
func parseIPLine(line string) (netip.Prefix, string, bool) {
	cidr, action, _ := strings.Cut(strings.TrimSpace(line), ",")
	cidr = strings.TrimSpace(cidr)
	if cidr == "" {
		return netip.Prefix{}, "", false
	}
	p, err := netip.ParsePrefix(cidr)
	if err != nil {
		addr, err := netip.ParseAddr(cidr)
		if err != nil {
			return netip.Prefix{}, "", false
		}
		p = netip.PrefixFrom(addr, addr.BitLen())
	}
	return p.Masked(), action, true
}

// ipKey 返回规整后的网段，供保存时去重。解析不了返回空字符串。
// 1.1.1.1 和 1.1.1.1/32、10.1.2.3/8 和 10.0.0.0/8 都是同一个网段。
func ipKey(line string) string {
	p, _, ok := parseIPLine(line)
	if !ok {
		return ""
	}
	return p.String()
}

// setIPRules 用文本重建 IP 段规则表。同一网段后出现的行覆盖前面的。
func setIPRules(text string) {
	t := &ipTable{routes: map[netip.Prefix]int{}}
	for _, line := range strings.Split(text, "\n") {
		p, action, ok := parseIPLine(line)
		if !ok {
			continue
		}
		t.routes[p] = parseAction(action)
		if !slices.Contains(t.bits, p.Bits()) {
			t.bits = append(t.bits, p.Bits())
		}
	}
	slices.SortFunc(t.bits, func(a, b int) int { return b - a })
	ipRules.Store(t)
}

// MatchIP 返回 ip 命中的 IP 段规则动作。ip 无效（目标是域名）时查不到。
func MatchIP(ip netip.Addr) (int, bool) {
	t := ipRules.Load()
	if t == nil {
		return 0, false
	}
	ip = ip.Unmap()
	for _, b := range t.bits {
		p, err := ip.Prefix(b)
		if err != nil {
			continue
		}
		if r, ok := t.routes[p]; ok {
			return r, true
		}
	}
	return 0, false
}
