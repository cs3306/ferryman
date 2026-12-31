package uplink

import (
	"errors"
	"net"
	"net/netip"
	"os"
	"testing"
	"time"

	"golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

func TestPhysicalDefaults(t *testing.T) {
	ifaces := []net.Interface{
		{Index: 1, Name: "lo0", Flags: net.FlagUp | net.FlagLoopback},
		{Index: 2, Name: "en0", Flags: net.FlagUp},
		{Index: 3, Name: "en1", Flags: net.FlagUp},
		{Index: 4, Name: "utun7", Flags: net.FlagUp},
		{Index: 5, Name: "en2"},
	}
	v4, v6 := &route.Inet4Addr{}, &route.Inet6Addr{}
	entry := func(idx, flags int, addr route.Addr) route.Message {
		return &route.RouteMessage{Index: idx, Flags: unix.RTF_UP | flags, Addrs: []route.Addr{addr, nil, addr}}
	}
	rib := []route.Message{
		entry(3, unix.RTF_IFSCOPE, v4), entry(2, 0, v4), entry(3, 0, v6), entry(2, unix.RTF_IFSCOPE, v6),
		entry(4, 0, v4), entry(4, 0, v6), entry(1, 0, v6), entry(5, 0, v4), entry(3, unix.RTF_HOST, v4),
		entry(2, unix.RTF_BLACKHOLE, v6), entry(3, unix.RTF_REJECT, v4),
		&route.RouteMessage{Index: 3, Flags: unix.RTF_UP, Addrs: []route.Addr{v4, nil, &route.Inet4Addr{IP: [4]byte{248}}}},
	}
	if got := defaults(rib, ifaces); got != [2]int{2, 3} {
		t.Fatal(got)
	}
	ifaces[1].Flags = 0
	if got := defaults(rib, ifaces); got != [2]int{3, 3} {
		t.Fatal(got)
	}
	ifaces[2].Flags = 0
	if got := defaults(rib, ifaces); got != [2]int{} {
		t.Fatal(got)
	}
}

func TestBoundInterface(t *testing.T) {
	lo, err := net.InterfaceByName("lo0")
	if err != nil {
		t.Fatal(err)
	}
	for _, test := range []struct {
		network, addr      string
		family, level, opt int
	}{
		{"udp4", "192.0.2.9", unix.AF_INET, unix.IPPROTO_IP, unix.IP_BOUND_IF},
		{"udp6", "2001:db8::8", unix.AF_INET6, unix.IPPROTO_IPV6, unix.IPV6_BOUND_IF},
		{"udp6", "192.0.2.9", unix.AF_INET6, unix.IPPROTO_IPV6, unix.IPV6_BOUND_IF},
	} {
		fd, err := unix.Socket(test.family, unix.SOCK_DGRAM, 0)
		if err != nil {
			t.Fatal(err)
		}
		f := os.NewFile(uintptr(fd), "test")
		defer f.Close()
		raw, err := f.SyscallConn()
		if err != nil {
			t.Fatal(err)
		}
		dst := netip.MustParseAddr(test.addr)
		v := links{}
		if err = bind(test.network, dst, raw, v); !errors.Is(err, unix.ENETUNREACH) {
			t.Fatal("unbound", err)
		}
		v.local = map[netip.Addr]bool{dst: true}
		if err = bind(test.network, dst, nil, v); err != nil {
			t.Fatal("local", err)
		}
		v.local = nil
		if dst.Is4() {
			v.index[0] = lo.Index
		} else {
			v.index[1] = lo.Index
		}
		if err = bind(test.network, dst, raw, v); err != nil {
			t.Fatal(err)
		}
		got, err := unix.GetsockoptInt(fd, test.level, test.opt)
		if err != nil || got != lo.Index {
			t.Fatal(test, got, err)
		}
	}
	for _, addr := range []string{"127.0.0.1", "::1", "0.0.0.0", "::"} {
		if err := Bind("tcp", netip.MustParseAddr(addr), nil); err != nil {
			t.Fatal(err)
		}
	}
}

func TestLease(t *testing.T) {
	expires = time.Now().Add(time.Minute)
	done := Hold()
	if !Active() || !expires.IsZero() {
		t.Fatal("old routes")
	}
	next := Hold()
	done()
	if !Active() {
		t.Fatal("released too early")
	}
	next()
	if Active() {
		t.Fatal("still active")
	}
}
