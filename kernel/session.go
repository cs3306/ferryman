// 探测与停机的同步顺序沿用 AndroidLibXrayLite 的 libv2ray_main.go（LGPL-3.0）。
package kernel

import (
	"context"
	"os"
	"runtime"
	"strconv"
	"sync"
	"sync/atomic"

	"github.com/xtls/xray-core/common/platform"
)

type Events interface{ Stopped() }
type Traffic struct{ Down, Up int64 }

type Session struct {
	mu      sync.Mutex
	events  Events
	current *running
	pending atomic.Pointer[running]
}

type running struct {
	release func()
	*engine
	probes sync.WaitGroup
	ctx    context.Context
	cancel context.CancelFunc
}

type options struct {
	TunFd       int
	MTU         int
	BypassChina bool
	ProxyPort   int
	// 空字符串表示用默认值，见 dnsconfig.go。
	RemoteDNS, DirectDNS, BootstrapDNS string
}

func NewSession(e Events) *Session { return &Session{events: e} }

func (s *Session) Start(proxy, optionsJSON string) (err error) {
	defer protect(&err)
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.current != nil {
		return nil
	}
	opts := options{TunFd: -1, MTU: 1500}
	if len(optionsJSON) > 4096 || !boundedJSON(optionsJSON, &opts) || opts.ProxyPort < 0 || opts.ProxyPort > 65535 {
		return invalid
	}
	if opts.TunFd >= 0 && (runtime.GOOS != "android" && runtime.GOOS != "darwin" || opts.MTU < 576 || opts.MTU > 65535) {
		return invalid
	}
	dnsCfg, ok := opts.dns()
	if !ok {
		return invalid
	}
	setDNS(dnsCfg)
	var release func()
	if opts.TunFd >= 0 && holdTun != nil {
		release = holdTun()
		defer func() {
			if s.current == nil {
				release()
			}
		}()
	}
	e := newEngine(context.Background())
	defer func() {
		if s.current == nil {
			e.Close()
		}
	}()
	if e.routingWith(opts.BypassChina, dnsCfg) != nil || e.addProxy("proxy", proxy) != nil || e.builtin("direct", "freedom", fields{"domainStrategy": "ForceIPv4"}) != nil || e.builtin("dns", "dns", fields{}) != nil {
		return invalid
	}
	e.AddComponents(e.Inbound)
	sniff := fields{"enabled": true, "destOverride": []string{"http", "tls", "quic"}, "routeOnly": true}
	if opts.ProxyPort > 0 {
		if e.addEntry(fields{"tag": "mixed", "protocol": "mixed", "listen": "127.0.0.1", "port": opts.ProxyPort, "settings": fields{"udp": true, "ip": "127.0.0.1"}, "sniffing": sniff}, entryProxy) != nil {
			return invalid
		}
	}
	if opts.TunFd >= 0 {
		if e.addEntry(fields{"tag": "tun", "protocol": "tun", "settings": fields{"name": "freeferry", "mtu": opts.MTU}, "sniffing": sniff}, entryProxy) != nil {
			return invalid
		}
	}
	if e.start(opts.TunFd) != nil {
		return invalid
	}
	ctx, cancel := context.WithCancel(e.Ctx)
	r := &running{release: release, engine: e, ctx: ctx, cancel: cancel}
	s.pending.Store(nil)
	s.current = r
	watch := func() { s.failed(r) }
	context.AfterFunc(e.Ctx, watch)
	for _, h := range e.Inbound.ListHandlers(e.Ctx) {
		context.AfterFunc(h.Ctx, watch)
	}
	return nil
}

var tunMu sync.Mutex

func (e *engine) start(fd int) error {
	if fd < 0 {
		return e.Start()
	}
	tunMu.Lock()
	defer tunMu.Unlock()
	old, set := os.LookupEnv(platform.TunFdKey)
	if err := os.Setenv(platform.TunFdKey, strconv.Itoa(fd)); err != nil {
		return err
	}
	if set {
		defer os.Setenv(platform.TunFdKey, old)
	} else {
		defer os.Unsetenv(platform.TunFdKey)
	}
	return e.Start()
}

func (s *Session) failed(r *running) {
	s.mu.Lock()
	if s.current != r {
		s.mu.Unlock()
		return
	}
	s.stopLocked()
	cb := s.events
	if cb != nil {
		s.pending.Store(r)
	}
	s.mu.Unlock()
	if cb != nil && s.pending.CompareAndSwap(r, nil) {
		defer func() { recover() }()
		cb.Stopped()
	}
}
func (s *Session) stopLocked() {
	r := s.current
	if r == nil {
		return
	}
	s.current = nil
	r.cancel()
	r.probes.Wait()
	if r.release != nil {
		defer r.release()
	}
	r.Close()
}
func (s *Session) Stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.pending.Store(nil)
	s.stopLocked()
}
func (s *Session) Running() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.current != nil && s.current.ctx.Err() == nil
}

func (s *Session) probe() *running {
	s.mu.Lock()
	defer s.mu.Unlock()
	r := s.current
	if r != nil {
		r.probes.Add(1)
	}
	return r
}

// 探测既随会话结束，也可单独取消。
func (s *Session) probeContext(request context.Context) (*running, context.Context, func()) {
	r := s.probe()
	if r == nil {
		return nil, nil, nil
	}
	ctx, cancel := context.WithCancel(r.ctx)
	stop := context.AfterFunc(request, cancel)
	return r, ctx, func() {
		stop()
		cancel()
		r.probes.Done()
	}
}

func (e *engine) traffic() *Traffic {
	read := func(direction string) int64 {
		if c := e.Stats.GetCounter("outbound>>>proxy>>>traffic>>>" + direction); c != nil {
			return c.Set(0)
		}
		return 0
	}
	return &Traffic{Down: read("downlink"), Up: read("uplink")}
}
func (s *Session) Traffic() *Traffic {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.current == nil {
		return &Traffic{}
	}
	return s.current.traffic()
}
