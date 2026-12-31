package main

import (
	"context"
	"net"
	"net/netip"
	"os"
	"time"

	"freeferry/kernel/internal/uplink"

	"golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

func ip(a route.Addr) netip.Addr {
	switch v := a.(type) {
	case *route.Inet4Addr:
		return netip.AddrFrom4(v.IP)
	case *route.Inet6Addr:
		return netip.AddrFrom16(v.IP)
	}
	return netip.Addr{}
}

func defaults(messages []route.Message) routes {
	const skip = unix.RTF_IFSCOPE | unix.RTF_REJECT | unix.RTF_BLACKHOLE | unix.RTF_HOST
	var result routes
	for _, msg := range messages {
		m, ok := msg.(*route.RouteMessage)
		if !ok || m.Index == 0 || m.Flags&unix.RTF_UP == 0 || m.Flags&skip != 0 || len(m.Addrs) <= unix.RTAX_NETMASK {
			continue
		}
		dst, mask := ip(m.Addrs[unix.RTAX_DST]), ip(m.Addrs[unix.RTAX_NETMASK])
		if !dst.IsUnspecified() || mask.IsValid() && !mask.IsUnspecified() {
			continue
		}
		i := 0
		if dst.Is6() {
			i = 1
		}
		result[i] = gateway{index: m.Index, next: ip(m.Addrs[unix.RTAX_GATEWAY])}
	}
	return result
}

func currentRoutes() (routes, error) {
	b, err := route.FetchRIB(unix.AF_UNSPEC, route.RIBTypeRoute, 0)
	if err != nil {
		return routes{}, err
	}
	messages, err := route.ParseRIB(route.RIBTypeRoute, b)
	if err != nil {
		return routes{}, err
	}
	r := defaults(messages)
	// 两个 Wi-Fi 可能用同一个接口和网关。
	for i, g := range r {
		if g.index == 0 {
			continue
		}
		iface, err := net.InterfaceByIndex(g.index)
		if err != nil {
			continue
		}
		addrs, _ := iface.Addrs()
		for _, addr := range addrs {
			prefix, err := netip.ParsePrefix(addr.String())
			a := prefix.Addr()
			if err == nil && a.Is4() == (i == 0) && a.IsGlobalUnicast() {
				r[i].local = a.String()
				break
			}
		}
	}
	return r, nil
}

func routeChanges(ctx context.Context, ch chan<- struct{}) {
	defer close(ch)
	fd, err := unix.Socket(unix.AF_ROUTE, unix.SOCK_RAW, unix.AF_UNSPEC)
	if err != nil {
		return
	}
	unix.CloseOnExec(fd)
	if unix.SetNonblock(fd, true) != nil {
		unix.Close(fd)
		return
	}
	f := os.NewFile(uintptr(fd), "route")
	defer f.Close()
	stop := context.AfterFunc(ctx, func() { f.Close() })
	defer stop()
	var b [8192]byte
	for {
		n, err := f.Read(b[:])
		if err != nil {
			return
		}
		if n < 4 {
			continue
		}
		switch b[3] {
		case unix.RTM_IFINFO, unix.RTM_IFINFO2, unix.RTM_NEWADDR, unix.RTM_DELADDR:
			notify(ch)
		case unix.RTM_ADD, unix.RTM_CHANGE, unix.RTM_DELETE:
			// 忽略 ARP 等主机缓存的变动。
			msgs, err := route.ParseRIB(route.RIBTypeRoute, b[:n])
			if err != nil {
				notify(ch)
				continue
			}
			for _, msg := range msgs {
				if m, ok := msg.(*route.RouteMessage); ok && m.Flags&unix.RTF_HOST == 0 {
					notify(ch)
					break
				}
			}
		}
	}
}

func watchNetwork(ctx context.Context, emit func(message), refresh chan<- struct{}) {
	changes := make(chan struct{}, 1)
	go routeChanges(ctx, changes)
	start := time.Now()
	// Round(0) 去掉单调钟；macOS 睡眠时只有墙钟继续走。
	drift := func() time.Duration {
		now := time.Now()
		return now.Round(0).Sub(start.Round(0)) - now.Sub(start)
	}
	watchChanges(ctx, emit, refresh, changes, currentRoutes, drift)
}

func watchChanges(ctx context.Context, emit func(message), refresh chan<- struct{}, changes <-chan struct{},
	read func() (routes, error), drift func() time.Duration) {
	networkEvents{changes: changes, read: read, drift: drift, invalidate: uplink.Invalidate}.watch(ctx, emit, refresh)
}
