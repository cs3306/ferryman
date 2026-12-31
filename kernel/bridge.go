package kernel

import (
	"context"
	"io"
	"net"
	"sync"
	"time"

	C "github.com/metacubex/mihomo/constant"
	dt "github.com/xtls/xray-core/app/dns/types"
	"github.com/xtls/xray-core/app/stats"
	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/common/signal"
)

type bridge struct {
	adapter  C.ProxyAdapter
	dns      dt.Client
	up, down stats.Counter
}

func target(ctx context.Context) xnet.Destination {
	a := session.OutboundsFromContext(ctx)
	return a[len(a)-1].Target
}
func (b *bridge) Close() (err error) { defer protect(&err); return b.adapter.Close() }

func (b *bridge) udpAddr(ctx context.Context, d xnet.Destination) (*net.UDPAddr, error) {
	if d.Address.Family().IsDomain() {
		// mihomo 的 ResolveUDP 会自行查询，先经当前实例的分流 DNS 解析。
		ips, _, err := b.dns.LookupIP(ctx, d.Address.Domain(), dt.IPOption{IPv4Enable: true})
		if err != nil || len(ips) == 0 {
			return nil, unreachable
		}
		d.Address = xnet.IPAddress(ips[0])
	}
	return &net.UDPAddr{IP: d.Address.IP(), Port: int(d.Port)}, nil
}

func (b *bridge) Process(ctx context.Context, l *buf.Link) (err error) {
	defer protect(&err)
	d := target(ctx)
	m := &C.Metadata{NetWork: C.TCP}
	dial, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if d.Network == xnet.Network_UDP {
		addr, err := b.udpAddr(dial, d)
		if err != nil {
			return err
		}
		m.NetWork = C.UDP
		if err = m.SetRemoteAddress(addr.String()); err != nil {
			return err
		}
		pc, err := b.adapter.ListenPacketContext(dial, m)
		if err != nil {
			return err
		}
		cancel()
		return relay(ctx, l, pc, func(t *signal.ActivityTimer) error {
			for {
				packets, err := l.Reader.ReadMultiBuffer()
				if len(packets) > 0 {
					if e := b.send(ctx, pc, addr, packets); e != nil {
						return e
					}
					t.Update()
				}
				if err != nil {
					return err
				}
			}
		}, func(t *signal.ActivityTimer) error { return b.receive(pc, l.Writer, t) })
	}
	if err = m.SetRemoteAddress(d.NetAddr()); err != nil {
		return err
	}
	c, err := b.adapter.DialContext(dial, m)
	if err != nil {
		return err
	}
	cancel()
	return relay(ctx, l, c, func(t *signal.ActivityTimer) error {
		return buf.Copy(l.Reader, buf.NewWriter(c), buf.AddToStatCounter(b.up), buf.UpdateActivity(t))
	}, func(t *signal.ActivityTimer) error {
		return buf.Copy(buf.NewReader(c), l.Writer, buf.AddToStatCounter(b.down), buf.UpdateActivity(t))
	})
}

func relay(ctx context.Context, l *buf.Link, c io.Closer, upload, download func(*signal.ActivityTimer) error) error {
	closeConn := sync.OnceFunc(func() {
		defer func() { recover() }()
		_ = c.Close()
	})
	defer closeConn()
	ctx, cancel := context.WithCancel(ctx)
	timer := signal.CancelAfterInactivity(ctx, cancel, 2*time.Minute)
	defer timer.SetTimeout(0)
	stop := context.AfterFunc(ctx, func() { closeConn(); abort(l) })
	defer stop()
	// TUN 的读端由调用方在 Dispatch 返回后关闭，不能在这里等它先退出。
	go func() {
		defer func() {
			if recover() != nil {
				closeConn()
			}
		}()
		if err := upload(timer); err != nil {
			closeConn()
			return
		}
		if w, ok := c.(interface{ CloseWrite() error }); ok {
			w.CloseWrite()
		}
		timer.SetTimeout(2 * time.Second)
	}()
	err := download(timer)
	common.Interrupt(l.Reader)
	return err
}

func (b *bridge) send(ctx context.Context, pc net.PacketConn, defaultAddr *net.UDPAddr, packets buf.MultiBuffer) error {
	defer buf.ReleaseMulti(packets)
	for _, packet := range packets {
		addr := defaultAddr
		if packet.UDP != nil {
			var err error
			addr, err = b.udpAddr(ctx, *packet.UDP)
			if err != nil {
				return err
			}
		}
		n, err := pc.WriteTo(packet.Bytes(), addr)
		b.up.Add(int64(n))
		if err != nil {
			return err
		}
	}
	return nil
}

func (b *bridge) receive(pc net.PacketConn, w buf.Writer, t *signal.ActivityTimer) error {
	for {
		packet := buf.NewWithSize(65536)
		n, from, err := pc.ReadFrom(packet.Extend(65536))
		if err != nil {
			packet.Release()
			return err
		}
		t.Update()
		dest, err := xnet.ParseDestination("udp:" + from.String())
		if err != nil {
			packet.Release()
			return err
		}
		packet.Resize(0, int32(n))
		packet.UDP = &dest
		b.down.Add(int64(n))
		if err = w.WriteMultiBuffer(buf.MultiBuffer{packet}); err != nil {
			return err
		}
	}
}
