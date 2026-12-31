package main

import (
	"bufio"
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"strings"
	"time"

	"freeferry/kernel/internal/helper"

	"golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

func openTun() (*os.File, string, error) {
	const sysprotoControl, utunIfname = 2, 2
	fd, err := unix.Socket(unix.AF_SYSTEM, unix.SOCK_DGRAM, sysprotoControl)
	if err != nil {
		return nil, "", err
	}
	unix.CloseOnExec(fd)
	f := os.NewFile(uintptr(fd), "utun")
	var info unix.CtlInfo
	copy(info.Name[:], "com.apple.net.utun_control")
	err = unix.IoctlCtlInfo(fd, &info)
	if err == nil {
		err = unix.Connect(fd, &unix.SockaddrCtl{ID: info.Id})
	}
	if err == nil {
		name, e := unix.GetsockoptString(fd, sysprotoControl, utunIfname)
		if e == nil && helper.ValidName(name) {
			return f, name, nil
		}
		err = unix.EINVAL
	}
	f.Close()
	return nil, "", err
}

func configure(ctx context.Context, name string) (int, error) {
	const ifconfig = "/sbin/ifconfig"
	if err := execute(ctx, ifconfig, name, "inet", "192.0.2.2", "192.0.2.1", "netmask", "255.255.255.252", "mtu", "1500", "up"); err != nil {
		return 0, err
	}
	if err := execute(ctx, ifconfig, name, "inet6", "2001:db8::2", "prefixlen", "126", "alias"); err != nil {
		return 0, err
	}
	iface, err := net.InterfaceByName(name)
	if err != nil {
		return 0, err
	}
	return iface.Index, nil
}

// 同 Routes.kt，只拆分含有例外地址的前缀。0 开头的两段是 macOS 才要避开的：路由的起点和默认路由
// 一样时，系统替绑定了网卡的连接找默认路由会错拿到这一条，内核自己就出不去了。
func publicRoutes() []netip.Prefix {
	var holes, result []netip.Prefix
	for _, s := range strings.Fields(`
		0.0.0.0/8 10.0.0.0/8 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.168.0.0/16
		224.0.0.0/4 255.255.255.255/32 ::/16 fc00::/7 fe80::/10 ff00::/8`) {
		holes = append(holes, netip.MustParsePrefix(s))
	}
	var split func(netip.Prefix)
	split = func(p netip.Prefix) {
		for _, h := range holes {
			if p == h {
				return
			}
			if !p.Contains(h.Addr()) {
				continue
			}
			b := p.Bits()
			split(netip.PrefixFrom(p.Addr(), b+1))
			addr := p.Addr().AsSlice()
			addr[b/8] |= 128 >> (b % 8)
			a, _ := netip.AddrFromSlice(addr)
			split(netip.PrefixFrom(a, b+1))
			return
		}
		result = append(result, p)
	}
	split(netip.MustParsePrefix("0.0.0.0/0"))
	split(netip.MustParsePrefix("::/0"))
	return result
}

func changeRoute(index int, p netip.Prefix, add bool) error {
	mask, _ := netip.AddrFromSlice(net.CIDRMask(p.Bits(), p.Addr().BitLen()))
	addr := func(a netip.Addr) route.Addr {
		if a.Is4() {
			return &route.Inet4Addr{IP: a.As4()}
		}
		return &route.Inet6Addr{IP: a.As16()}
	}
	m := route.RouteMessage{
		Type: unix.RTM_DELETE, Version: unix.RTM_VERSION, Index: index,
		Flags: unix.RTF_STATIC, Seq: 1, ID: uintptr(os.Getpid()),
		Addrs: []route.Addr{
			unix.RTAX_DST:     addr(p.Addr()),
			unix.RTAX_GATEWAY: &route.LinkAddr{Index: index},
			unix.RTAX_NETMASK: addr(mask),
		},
	}
	if add {
		m.Type = unix.RTM_ADD
		m.Flags |= unix.RTF_UP
	}
	if p.IsSingleIP() {
		m.Flags |= unix.RTF_HOST
	}
	data, err := m.Marshal()
	if err != nil {
		return err
	}
	fd, err := unix.Socket(unix.AF_ROUTE, unix.SOCK_RAW, 0)
	if err != nil {
		return err
	}
	defer unix.Close(fd)
	_, err = unix.Write(fd, data)
	return err
}

const scutil = "/usr/sbin/scutil"
const dnsKey = "State:/Network/Service/app.freeferry/DNS"
const dnsSetup = `d.init
d.add ServerAddresses * 1.1.1.1
d.add SupplementalMatchDomains * ""
add ` + dnsKey + ` temporary
`

func startDNS(ctx context.Context, cancel context.CancelFunc) (func(), error) {
	// 保持管道打开。即使组件被强杀，EOF 也会让 scutil 退出并撤销临时键。
	cmd := command(context.Background(), scutil)
	in, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	out, err := cmd.StdoutPipe()
	if err != nil {
		return nil, err
	}
	if err = cmd.Start(); err != nil {
		return nil, err
	}
	done := make(chan struct{})
	go func() { cmd.Wait(); cancel(); close(done) }()
	stop := func() { in.Close(); cmd.Process.Kill(); <-done }
	ctx, end := context.WithTimeout(ctx, 4*time.Second)
	defer end()
	defer context.AfterFunc(ctx, func() { cmd.Process.Kill() })()
	// 由写入的同一个 scutil 读回来。另起一个 scutil -w 去等，键抢先写好时它会白等到超时。
	if _, err = io.WriteString(in, dnsSetup+"show "+dnsKey+"\n"); err == nil {
		_, err = bufio.NewReader(out).ReadString('}')
	}
	return stop, err
}

func flush(ctx context.Context) error {
	return errors.Join(
		execute(ctx, "/usr/bin/dscacheutil", "-flushcache"),
		execute(ctx, "/usr/bin/killall", "-HUP", "mDNSResponder"),
	)
}
