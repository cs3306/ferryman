package kernel

import (
	"errors"
	"net"
	"net/netip"
	"strings"
	"syscall"
	"testing"

	"github.com/metacubex/mihomo/component/resolver"
	C "github.com/metacubex/mihomo/constant"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/transport/internet"
)

func TestSocketControls(t *testing.T) {
	ctx := t.Context()
	const address = "127.0.0.1:12345"
	original := bindSocket
	defer func() { bindSocket = original }()
	var seen []string
	bindSocket = func(network string, dst netip.Addr, _ syscall.RawConn) error {
		if dst.String() != "127.0.0.1" {
			t.Errorf("destination %s", dst)
		}
		seen = append(seen, network)
		return errors.New("test")
	}
	plain := bootstrap()
	if controlSocket("tcp4", address, nil) != nil || fallbackResolver() != net.DefaultResolver || resolver.ProxyServerHostResolver.Invalid() {
		t.Fatal("ordinary mode")
	}
	release := holdTun()
	defer release()
	if !resolver.ProxyServerHostResolver.Invalid() || !resolver.DefaultResolver.Invalid() || fallbackResolver() == net.DefaultResolver || bootstrap() == plain {
		t.Fatal("resolver bypass")
	}
	if err := controlSocket("tcp4", "bad", nil); err == nil {
		t.Fatal("invalid address")
	}
	expect := func(kind string, err error) {
		t.Helper()
		if err == nil || len(seen) != 1 || !strings.HasPrefix(seen[0], kind) {
			t.Fatalf("want %s got %v %v", kind, seen, err)
		}
		seen = nil
	}
	for _, kind := range []string{"tcp", "udp"} {
		dest, err := xnet.ParseDestination(kind + ":" + address)
		check(t, err)
		_, err = internet.DialSystem(ctx, dest, nil)
		expect(kind, err)
		_, err = fallbackResolver().Dial(ctx, kind, address)
		expect(kind, err)
	}
	dest, err := xnet.ParseDestination("tcp:" + address)
	check(t, err)
	r := &realityExit{dest: dest}
	if r.probe(ctx) != unknown || len(seen) != 1 || !strings.HasPrefix(seen[0], "tcp") {
		t.Fatal("Reality socket bypass")
	}
	seen = nil
	tr, closeTransport := transport(ctx, nil, "")
	defer closeTransport()
	_, err = tr.DialContext(ctx, "tcp", address)
	expect("tcp", err)
	x, err := prepare(fields{"type": "ssr", "server": "127.0.0.1", "port": 12345, "cipher": "aes-256-cfb", "password": "pw", "obfs": "plain", "protocol": "origin"})
	check(t, err)
	defer x.borrowed.Close()
	m := &C.Metadata{DstIP: netip.MustParseAddr("127.0.0.1"), DstPort: 8080}
	_, err = x.borrowed.DialContext(ctx, m)
	expect("tcp", err)
	_, err = x.borrowed.ListenPacketContext(ctx, m)
	expect("udp", err)
}
