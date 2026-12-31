package uplink

import (
	"net"
	"net/netip"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

// 组件连接和使用描述符的会话各持一份，切换会话时不能暂停绑定。
var users atomic.Int32

func Hold() func() {
	if users.Add(1) == 1 {
		Invalidate()
	}
	return func() { users.Add(-1) }
}

func Active() bool { return users.Load() > 0 }

type links struct {
	index [2]int
	local map[netip.Addr]bool
}

var (
	mu      sync.Mutex
	current links
	expires time.Time
)

func Invalidate() {
	mu.Lock()
	expires = time.Time{}
	mu.Unlock()
}

func snapshot() links {
	mu.Lock()
	defer mu.Unlock()
	if time.Now().After(expires) {
		current = readLinks()
		expires = time.Now().Add(time.Second)
	}
	return current
}

func readLinks() links {
	buf, err := route.FetchRIB(unix.AF_UNSPEC, route.RIBTypeRoute, 0)
	if err != nil {
		return links{}
	}
	msgs, err := route.ParseRIB(route.RIBTypeRoute, buf)
	if err != nil {
		return links{}
	}
	ifaces, err := net.Interfaces()
	if err != nil {
		return links{}
	}
	v := links{index: defaults(msgs, ifaces), local: make(map[netip.Addr]bool)}
	addrs, _ := net.InterfaceAddrs()
	for _, a := range addrs {
		if ip, ok := a.(*net.IPNet); ok {
			addr, _ := netip.AddrFromSlice(ip.IP)
			v.local[addr.Unmap()] = true
		}
	}
	return v
}

func defaults(msgs []route.Message, ifaces []net.Interface) (index [2]int) {
	allowed := make(map[int]bool)
	for _, i := range ifaces {
		allowed[i.Index] = i.Flags&net.FlagUp != 0 && i.Flags&net.FlagLoopback == 0 && !strings.HasPrefix(i.Name, "utun")
	}
	ip := func(a route.Addr) netip.Addr {
		switch x := a.(type) {
		case *route.Inet4Addr:
			return netip.AddrFrom4(x.IP)
		case *route.Inet6Addr:
			return netip.AddrFrom16(x.IP)
		}
		return netip.Addr{}
	}
	// 其他 VPN 占了全局默认路由时，物理网卡可能只剩有作用域的默认路由。
	for _, msg := range msgs {
		m, ok := msg.(*route.RouteMessage)
		if !ok || !allowed[m.Index] || m.Flags&unix.RTF_UP == 0 || m.Flags&(unix.RTF_HOST|unix.RTF_BLACKHOLE|unix.RTF_REJECT) != 0 || len(m.Addrs) <= unix.RTAX_NETMASK {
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
		if index[i] == 0 || m.Flags&unix.RTF_IFSCOPE == 0 {
			index[i] = m.Index
		}
	}
	return
}

func Bind(network string, dst netip.Addr, c syscall.RawConn) error {
	if dst.IsLoopback() || dst.IsUnspecified() {
		return nil
	}
	return bind(network, dst, c, snapshot())
}

func bind(network string, dst netip.Addr, c syscall.RawConn, v links) error {
	if v.local[dst.WithZone("")] {
		return nil
	}
	index := v.index[0]
	if dst.Is6() {
		index = v.index[1]
	}
	if index == 0 {
		return unix.ENETUNREACH
	}
	// 双栈 UDP 套接字即使发往 IPv4 也只能设 IPV6_BOUND_IF。
	level, opt := unix.IPPROTO_IP, unix.IP_BOUND_IF
	if strings.HasSuffix(network, "6") {
		level, opt = unix.IPPROTO_IPV6, unix.IPV6_BOUND_IF
	}
	var inner error
	if err := c.Control(func(fd uintptr) { inner = unix.SetsockoptInt(int(fd), level, opt, index) }); err != nil {
		return err
	}
	return inner
}
