//go:build darwin || windows

package main

import (
	"net/netip"
	"slices"
	"strings"
)

type winRoute struct {
	index int
	next  netip.Addr
	cost  uint64
}

// 路由表和地址表的枚举顺序不固定。同成本时按接口和网关稳定排序。
func bestRoutes(defaults []winRoute, addresses map[int][]netip.Addr) (result routes) {
	var costs [2]uint64
	for _, r := range defaults {
		i := 0
		if r.next.Is6() {
			i = 1
		}
		g := result[i]
		if g.index == 0 || r.cost < costs[i] || r.cost == costs[i] &&
			(r.index < g.index || r.index == g.index && r.next.Less(g.next)) {
			result[i], costs[i] = gateway{index: r.index, next: r.next}, r.cost
		}
	}
	for i, g := range result {
		var local []string
		for _, addr := range addresses[g.index] {
			if addr.Is4() == (i == 0) && addr.IsGlobalUnicast() {
				local = append(local, addr.String())
			}
		}
		slices.Sort(local)
		result[i].local = strings.Join(local, ",")
	}
	return result
}
