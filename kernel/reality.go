package kernel

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"time"

	dt "github.com/xtls/xray-core/app/dns/types"
	ob "github.com/xtls/xray-core/app/proxyman/outbound"
	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/proxy"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/reality"
	"google.golang.org/protobuf/proto"
)

type realityResult int

const (
	unknown realityResult = iota
	accepted
	// 只认不带 MLKEM 的老式握手。
	outdated
	// 服务端通，但新老握手都不认。
	rejected
)

type realityCheck struct {
	done   chan struct{}
	cancel context.CancelFunc
	result realityResult
}

type realityExit struct {
	primary       proxy.Outbound
	dest          xnet.Destination
	config        *reality.Config
	oldConfig     *reality.Config
	legacyOptions fields
	legacy        bridge

	mu      sync.Mutex
	pending *realityCheck
	result  realityResult
	closed  bool
}

func newRealityExit(p fields, primary proxy.Outbound, parent *ob.Handler, dns dt.Client) *realityExit {
	config := reality.ConfigFromStreamSettings(parent.StreamSettings)
	if config == nil {
		r := obj(p["reality-opts"])
		c, err := (&conf.REALITYConfig{
			Fingerprint: "chrome", ServerName: str(p["sni"]),
			PublicKey: str(r["public-key"]), ShortId: str(r["short-id"]),
		}).Build()
		if err != nil {
			return nil
		}
		config = c.(*reality.Config)
	}
	old := proto.Clone(config).(*reality.Config)
	// 钉住版本：它不带 MLKEM，自动更新的指纹以后可能会带。
	old.Fingerprint = "hellochrome_120"
	return &realityExit{
		primary:       primary,
		dest:          xnet.TCPDestination(xnet.ParseAddress(str(p["server"])), xnet.Port(integer(p["port"]))),
		config:        config,
		oldConfig:     old,
		legacyOptions: borrowOptions(p, false),
		legacy:        bridge{dns: dns, up: parent.UplinkCounter, down: parent.DownlinkCounter},
	}
}

func (r *realityExit) handshake(ctx context.Context, config *reality.Config) realityResult {
	defer func() { recover() }()
	// 与原生出口共用节点解析和套接字控制器。
	c, err := internet.DialSystem(ctx, r.dest, nil)
	if err != nil {
		return unknown
	}
	defer c.Close()
	var refused atomic.Bool
	_, err = reality.UClient(c, config, reality.WithProbe(ctx, &refused), r.dest)
	switch {
	case ctx.Err() != nil:
		return unknown
	case err == nil:
		return accepted
	case refused.Load():
		return rejected
	default:
		return unknown
	}
}

func (r *realityExit) check(ctx context.Context) realityResult {
	first := r.handshake(ctx, r.config)
	if first == accepted || r.legacyOptions == nil {
		return first
	}
	// 老 Xray 会把新式握手转去伪装网站，老 sing-box 直接断开，所以一律用老式握手再确认。
	switch second := r.handshake(ctx, r.oldConfig); {
	case second == accepted:
		return outdated
	case first == rejected && second == rejected:
		return rejected
	default:
		return unknown
	}
}

func (r *realityExit) probe(ctx context.Context) realityResult {
	r.mu.Lock()
	if r.closed || ctx.Err() != nil {
		r.mu.Unlock()
		return unknown
	}
	if result := r.result; result != unknown {
		r.mu.Unlock()
		return result
	}
	if c := r.pending; c != nil {
		r.mu.Unlock()
		select {
		case <-c.done:
			return c.result
		case <-ctx.Done():
			return unknown
		}
	}
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	c := &realityCheck{done: make(chan struct{}), cancel: cancel}
	r.pending = c
	r.mu.Unlock()

	c.result = r.check(ctx)
	cancel()
	if c.result == outdated {
		r.legacy.adapter = borrow(r.legacyOptions)
	}
	r.mu.Lock()
	// 本轮等待者共享失败，后来的连接再试。
	r.pending = nil
	r.result = c.result
	close(c.done)
	r.mu.Unlock()
	return c.result
}

func (r *realityExit) Process(ctx context.Context, l *buf.Link) error {
	result := unknown
	if r.legacyOptions != nil {
		result = r.probe(ctx)
	}
	switch {
	case ctx.Err() != nil:
		return ctx.Err()
	case result == rejected:
		return unreachable
	case result == outdated && r.legacy.adapter != nil:
		return r.legacy.Process(ctx, l)
	}
	return r.primary.Process(ctx, l)
}

func (r *realityExit) refused(ctx context.Context, nativeRejected bool) bool {
	if r.legacyOptions == nil {
		// 复用连接的传输可能没有把测速上下文传到握手。
		return nativeRejected || r.probe(ctx) == rejected
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.result == rejected
}

func (r *realityExit) Close() error {
	r.mu.Lock()
	r.closed = true
	c := r.pending
	r.mu.Unlock()
	if c != nil {
		c.cancel()
		<-c.done
	}
	err := common.Close(r.primary)
	if r.legacy.adapter != nil {
		err = errors.Join(err, r.legacy.Close())
	}
	return err
}
