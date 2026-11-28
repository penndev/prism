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

// setIPRules 解析 "网段[,DIRECT|REJECT|PROXY]"。不带掩码的单个 IP 按 /32 或 /128，解析不了的行忽略。
func setIPRules(text string) {
	t := &ipTable{routes: map[netip.Prefix]int{}}
	for _, line := range strings.Split(text, "\n") {
		cidr, action, _ := strings.Cut(strings.TrimSpace(line), ",")
		cidr = strings.TrimSpace(cidr)
		p, err := netip.ParsePrefix(cidr)
		if err != nil {
			addr, err := netip.ParseAddr(cidr)
			if err != nil {
				continue
			}
			p = netip.PrefixFrom(addr, addr.BitLen())
		}
		p = p.Masked()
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
