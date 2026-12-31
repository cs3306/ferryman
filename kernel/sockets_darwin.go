package kernel

import (
	"context"
	"net"
	"net/netip"
	"syscall"

	"freeferry/kernel/internal/uplink"
	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/xtls/xray-core/transport/internet"
)

var (
	holdTun      = uplink.Hold
	binding      = uplink.Active
	bindSocket   = uplink.Bind
	proxyOptions = []adapter.ProxyOption{adapter.WithDialerForAPI(macDialer{})}
)

func controlSocket(network, address string, c syscall.RawConn) error {
	if !binding() {
		return nil
	}
	a, err := netip.ParseAddrPort(address)
	if err != nil {
		return err
	}
	return bindSocket(network, a.Addr().Unmap(), c)
}

func installSockets() {
	internet.RegisterDialerController(controlSocket)
}

type macDialer struct{}

func (macDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	return dialer.DialContext(ctx, network, addr, dialer.WithNetDialer(&net.Dialer{Control: controlSocket}))
}

func (macDialer) ListenPacket(ctx context.Context, network, addr string, dest netip.AddrPort) (net.PacketConn, error) {
	if !binding() {
		return dialer.ListenPacket(ctx, network, addr, dest)
	}
	// mihomo 的全局 socket hook 在这里收到的是监听地址。
	lc := net.ListenConfig{Control: func(network, _ string, c syscall.RawConn) error {
		return controlSocket(network, dest.String(), c)
	}}
	return lc.ListenPacket(ctx, network, addr)
}

var boundResolver = &net.Resolver{PreferGo: true, Dial: (&net.Dialer{Control: controlSocket}).DialContext}

func fallbackResolver() *net.Resolver {
	if binding() {
		return boundResolver
	}
	return net.DefaultResolver
}

func directDial(ctx context.Context, network, addr string) (net.Conn, error) {
	d := net.Dialer{Timeout: directTimeout, Control: controlSocket, Resolver: fallbackResolver()}
	return d.DialContext(ctx, network, addr)
}
