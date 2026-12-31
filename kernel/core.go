package kernel

import (
	"context"
	"embed"
	"encoding/json"
	"io"
	"runtime/debug"
	"strconv"

	mlog "github.com/metacubex/mihomo/log"
	"github.com/xtls/xray-core/app/dispatcher"
	"github.com/xtls/xray-core/app/outbound"
	"github.com/xtls/xray-core/app/policy"
	"github.com/xtls/xray-core/app/proxyman"
	"github.com/xtls/xray-core/app/proxyman/inbound"
	ob "github.com/xtls/xray-core/app/proxyman/outbound"
	"github.com/xtls/xray-core/app/router"
	"github.com/xtls/xray-core/app/stats"
	"github.com/xtls/xray-core/common"
	"github.com/xtls/xray-core/common/buf"
	"github.com/xtls/xray-core/common/log"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/platform/filesystem"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/common/version"
	"github.com/xtls/xray-core/core/configpb"
	xr "github.com/xtls/xray-core/core/runtime"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/proxy"
	"github.com/xtls/xray-core/proxy/dns"
	"github.com/xtls/xray-core/proxy/freedom"
	"github.com/xtls/xray-core/proxy/http"
	"github.com/xtls/xray-core/proxy/hysteria"
	"github.com/xtls/xray-core/proxy/shadowsocks"
	ss2022 "github.com/xtls/xray-core/proxy/shadowsocks_2022"
	"github.com/xtls/xray-core/proxy/socks"
	"github.com/xtls/xray-core/proxy/trojan"
	"github.com/xtls/xray-core/proxy/tun"
	vless "github.com/xtls/xray-core/proxy/vless/outbound"
	vmess "github.com/xtls/xray-core/proxy/vmess/outbound"
	"github.com/xtls/xray-core/proxy/wireguard"
	"github.com/xtls/xray-core/transport/internet"
	"github.com/xtls/xray-core/transport/internet/grpc"
	"github.com/xtls/xray-core/transport/internet/httpupgrade"
	hy "github.com/xtls/xray-core/transport/internet/hysteria"
	"github.com/xtls/xray-core/transport/internet/raw"
	"github.com/xtls/xray-core/transport/internet/splithttp"
	"github.com/xtls/xray-core/transport/internet/websocket"
	"google.golang.org/protobuf/proto"
)

//go:embed data/*.dat
var assets embed.FS

type quiet struct{}

func (quiet) Handle(log.Message)     {}
func (quiet) Severity() log.Severity { return log.Severity_Unknown }

// 编的时候从 go.mod 填进来
var mihomo = "dev"

func Version() string { return "Xray " + version.String() + ", mihomo " + mihomo }

func init() {
	log.RegisterHandler(quiet{})
	mlog.SetLevel(mlog.SILENT)
	if strconv.IntSize == 32 && debug.SetMemoryLimit(-1) > 96<<20 {
		debug.SetMemoryLimit(96 << 20)
	}
	filesystem.OpenAsset = func(name string) (io.ReadCloser, int64, error) {
		f, err := assets.Open("data/" + name)
		if err != nil {
			return nil, 0, invalid
		}
		info, err := f.Stat()
		if err != nil {
			f.Close()
			return nil, 0, invalid
		}
		return f, info.Size(), nil
	}
	internet.Transports = map[string]internet.Transport{
		"raw":         {NewConfig: func() any { return new(raw.Config) }, NewDialer: internet.DialerFromFunc(raw.Dial), Listen: raw.ListenTCP},
		"websocket":   {NewConfig: func() any { return new(websocket.Config) }, NewDialer: internet.DialerFromFunc(websocket.Dial), Listen: websocket.ListenWS},
		"grpc":        {NewConfig: func() any { return new(grpc.Config) }, NewDialer: grpc.NewDialer, Listen: grpc.Listen},
		"httpupgrade": {NewConfig: func() any { return new(httpupgrade.Config) }, NewDialer: internet.DialerFromFunc(httpupgrade.Dial), Listen: httpupgrade.ListenHTTPUpgrade},
		"xhttp":       {NewConfig: func() any { return new(splithttp.Config) }, NewDialer: splithttp.NewDialer, Listen: splithttp.ListenXH},
		"hysteria":    {NewConfig: func() any { return new(hy.Config) }, NewDialer: hy.NewDialer, Listen: hy.Listen},
	}
	installResolvers()
}

func nativeProxy(ctx context.Context, msg *serial.TypedMessage) (p proxy.Outbound, c proto.Message, err error) {
	c, err = msg.GetInstance()
	if err != nil {
		return
	}
	switch v := c.(type) {
	case *vless.Config:
		p, err = vless.New(ctx, v)
	case *vmess.Config:
		p, err = vmess.New(ctx, v)
	case *trojan.ClientConfig:
		p, err = trojan.NewClient(ctx, v)
	case *shadowsocks.ClientConfig:
		p, err = shadowsocks.NewClient(ctx, v)
	case *ss2022.ClientConfig:
		p, err = ss2022.NewClient(ctx, v)
	case *hysteria.ClientConfig:
		p, err = hysteria.NewClient(ctx, v)
	case *wireguard.DeviceConfig:
		p, err = wireguard.NewClient(xr.ContextWithInstance(ctx, &xr.Instance{Policy: xr.MustFromContext(ctx).Policy, DNS: bootstrap()}), v)
	case *socks.ClientConfig:
		p, err = socks.NewClient(ctx, v)
	case *http.ClientConfig:
		p, err = http.NewClient(ctx, v)
	case *dns.Config:
		p, err = dns.New(ctx, v)
	case *freedom.Config:
		p, err = freedom.New(ctx, v)
	default:
		err = invalid
	}
	return
}

func entryProxy(ctx context.Context, msg *serial.TypedMessage) (p proxy.Inbound, c proto.Message, err error) {
	c, err = msg.GetInstance()
	if err != nil {
		return
	}
	switch v := c.(type) {
	case *tun.Config:
		p, err = tun.New(ctx, v)
	case *socks.ServerConfig:
		p, err = socks.NewServer(ctx, v)
	default:
		err = invalid
	}
	return
}

type engine struct {
	*xr.Instance
	slots chan struct{}
}

func newEngine(ctx context.Context) *engine {
	size, limit := int32(32), 4096
	if strconv.IntSize == 32 {
		size, limit = 16, 512
	}
	ctx = policy.ContextWithBufferPolicy(ctx, policy.Buffer{PerConnection: size << 10})
	e := &engine{xr.NewInstance(ctx), make(chan struct{}, limit)}
	e.Stats, _ = stats.NewManager(e.Ctx, &stats.Config{})
	c, _ := (&conf.PolicyConfig{Levels: map[uint32]*conf.Policy{0: {BufferSize: &size}}, System: &conf.SystemPolicy{StatsOutboundUplink: true, StatsOutboundDownlink: true}}).Build()
	e.Policy, _ = policy.New(e.Ctx, c)
	e.Outbound, _ = ob.New(e.Ctx, &proxyman.OutboundConfig{})
	e.Inbound, _ = inbound.New(e.Ctx, &proxyman.InboundConfig{})
	e.Router = new(router.Router)
	d := new(dispatcher.DefaultDispatcher)
	d.Init(e.Outbound, e.Router, e.Policy, e.Stats, nil)
	e.Dispatcher = d
	e.DNS = bootstrap()
	e.AddComponents(e.Stats, e.Policy, d, e.Router, e.Outbound)
	return e
}

func (e *engine) addEntry(cfg fields, makeProxy inbound.CreateProxy) error {
	b, err := json.Marshal(cfg)
	if err != nil {
		return invalid
	}
	var in conf.InboundDetourConfig
	if json.Unmarshal(b, &in) != nil {
		return invalid
	}
	c, err := in.Build()
	if err != nil {
		return err
	}
	h, err := inbound.NewHandler(e.Ctx, c, e.Policy, e.Stats, e.Dispatcher, makeProxy)
	if err != nil {
		return err
	}
	if err = e.Inbound.AddHandler(e.Ctx, h); err != nil {
		h.Close()
	}
	return err
}

func (e *engine) addExit(tag string, x exit, udp bool) (err error) {
	defer protect(&err)
	g := &guarded{slots: e.slots, udp: udp}
	cfg := x.native
	if x.borrowed != nil {
		cfg = &configpb.OutboundHandlerConfig{}
	}
	create := func(ctx context.Context, msg *serial.TypedMessage) (proxy.Outbound, proto.Message, error) {
		parent := ob.FromContext(ctx)
		var primary proxy.Outbound
		var config proto.Message
		var err error
		if x.borrowed != nil {
			primary = &bridge{x.borrowed, e.DNS, parent.UplinkCounter, parent.DownlinkCounter}
		} else {
			primary, config, err = nativeProxy(ctx, msg)
		}
		if err != nil || x.reality == nil {
			return primary, config, err
		}
		g.reality = newRealityExit(x.reality, primary, parent, e.DNS)
		if g.reality == nil {
			return nil, nil, invalid
		}
		return g.reality, config, nil
	}
	cfg.Tag = tag
	h, err := ob.NewHandler(e.Ctx, cfg, e.Policy, e.Stats, create)
	if err != nil {
		if x.borrowed != nil {
			x.borrowed.Close()
		}
		return err
	}
	g.Handler = h
	if err = e.Outbound.AddHandler(e.Ctx, g); err != nil {
		h.Close()
	}
	return err
}

func (e *engine) addProxy(tag, raw string) error {
	var p fields
	if len(raw) > maxNode || !boundedJSON(raw, &p) {
		return invalid
	}
	x, err := prepare(p)
	if err != nil {
		return invalid
	}
	return e.addExit(tag, x, p["udp"] == true)
}

type guarded struct {
	outbound.Handler
	slots   chan struct{}
	udp     bool
	reality *realityExit
}

func (h *guarded) Dispatch(ctx context.Context, l *buf.Link) {
	defer func() {
		if recover() != nil {
			abort(l)
		}
	}()
	if !h.udp && target(ctx).Network == xnet.Network_UDP {
		abort(l)
		return
	}
	select {
	case h.slots <- struct{}{}:
		defer func() { <-h.slots }()
		h.Handler.Dispatch(ctx, l)
	default:
		abort(l)
	}
}
func abort(l *buf.Link) { common.Interrupt(l.Reader); common.Interrupt(l.Writer) }
