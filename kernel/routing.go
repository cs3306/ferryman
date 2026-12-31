package kernel

import (
	"context"
	"encoding/json"
	"net"
	"net/netip"
	"sync"
	"time"

	"github.com/metacubex/mihomo/component/resolver"
	mdns "github.com/miekg/dns"
	"github.com/xtls/xray-core/app/dns"
	dt "github.com/xtls/xray-core/app/dns/types"
	xnet "github.com/xtls/xray-core/common/net"
	xr "github.com/xtls/xray-core/core/runtime"
	"github.com/xtls/xray-core/infra/conf"
	"github.com/xtls/xray-core/transport/internet"
)

func server(address, tag string) *conf.NameServerConfig {
	return &conf.NameServerConfig{Address: &conf.Address{Address: xnet.DomainAddress(address)}, Tag: tag, TimeoutMs: 6000}
}

// 节点本身还没连上，不能递归经它查询自己的地址。
func newBootstrap(address string) *dns.DNS {
	c, err := (&conf.DNSConfig{QueryStrategy: "UseIPv4", Servers: []*conf.NameServerConfig{server(address, "bootstrap")}}).Build()
	if err != nil {
		panic(invalid)
	}
	d, err := dns.New(context.Background(), c, nil, nil)
	if err != nil {
		panic(invalid)
	}
	return d
}

// 引导解析器按地址缓存。地址由 DNSSettings.Bootstrap 决定，默认值见 dnsconfig.go。
var bootstrapCache struct {
	sync.Mutex
	plain, bound         *dns.DNS
	plainAddr, boundAddr string
}

func bootstrap() *dns.DNS {
	address := currentDNS().Bootstrap
	c := &bootstrapCache
	c.Lock()
	defer c.Unlock()
	// 不能复用接管前已经建好的 DoH 连接。
	if binding() {
		if c.bound == nil || c.boundAddr != address {
			c.bound, c.boundAddr = newBootstrap(address), address
		}
		return c.bound
	}
	if c.plain == nil || c.plainAddr != address {
		c.plain, c.plainAddr = newBootstrap(address), address
	}
	return c.plain
}

type nodeResolver struct{}

func (nodeResolver) LookupIP(ctx context.Context, h string) ([]netip.Addr, error) {
	short, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	ips, _, err := bootstrap().LookupIP(short, h, dt.IPOption{IPv4Enable: true})
	if err != nil {
		// 上面那台在有的网络里连不上，退回系统自己的解析
		return fallbackResolver().LookupNetIP(ctx, "ip4", h)
	}
	var result []netip.Addr
	for _, ip := range ips {
		if a, ok := netip.AddrFromSlice(ip); ok {
			result = append(result, a.Unmap())
		}
	}
	if len(result) == 0 {
		return nil, unreachable
	}
	return result, nil
}
func (r nodeResolver) LookupIPv4(ctx context.Context, h string) ([]netip.Addr, error) {
	if a, err := netip.ParseAddr(h); err == nil {
		return []netip.Addr{a.Unmap()}, nil
	}
	return r.LookupIP(ctx, h)
}
func (nodeResolver) LookupIPv6(context.Context, string) ([]netip.Addr, error) {
	return nil, unreachable
}
func (nodeResolver) ResolveECH(context.Context, string) ([]byte, error) { return nil, unreachable }
func (nodeResolver) ExchangeContext(context.Context, *mdns.Msg) (*mdns.Msg, error) {
	return nil, unreachable
}

// 这个版本的 mihomo 只在 Invalid 返回 true 时选用指定的解析器。
func (nodeResolver) Invalid() bool    { return binding() }
func (nodeResolver) ClearCache()      {}
func (nodeResolver) ResetConnection() {}

type systemDialer struct{ internet.DefaultSystemDialer }

func (s *systemDialer) Dial(ctx context.Context, src xnet.Address, dest xnet.Destination, opt *internet.SocketConfig) (net.Conn, error) {
	if dest.Address.Family().IsDomain() {
		ips, err := (nodeResolver{}).LookupIP(ctx, dest.Address.Domain())
		if err != nil {
			return nil, err
		}
		dest.Address = xnet.IPAddress(ips[0].AsSlice())
	}
	return s.DefaultSystemDialer.Dial(ctx, src, dest, opt)
}

// 全局入口只装一次，不能让测速实例覆盖会话的 DNS。
type contextDNS struct{}

func (contextDNS) LookupIP(ctx context.Context, domain string, opt dt.IPOption) ([]net.IP, uint32, error) {
	e := xr.FromContext(ctx)
	if e == nil || e.DNS == nil {
		return nil, 0, unreachable
	}
	return e.DNS.LookupIP(ctx, domain, opt)
}
func installResolvers() {
	internet.InitSystemDialer(contextDNS{}, nil)
	installSockets()
	internet.UseAlternativeSystemDialer(&systemDialer{})
	resolver.ProxyServerHostResolver = nodeResolver{}
	resolver.DefaultResolver = nodeResolver{}
}

func routes(china bool) (*conf.DNSConfig, *conf.RouterConfig) {
	return routesWith(china, defaultDNS())
}

func routesWith(china bool, cfg DNSSettings) (*conf.DNSConfig, *conf.RouterConfig) {
	remote := server(cfg.Remote, "dns-remote")
	d := &conf.DNSConfig{Servers: []*conf.NameServerConfig{remote}, QueryStrategy: "UseIPv4", DisableFallbackIfMatch: true}
	r := &conf.RouterConfig{}
	add := func(tag, key string, value any) {
		b, _ := json.Marshal(fields{"outboundTag": tag, key: value})
		r.RuleList = append(r.RuleList, b)
	}
	// 内置解析器的上游连接不能再被 53 端口规则劫持。
	add("proxy", "inboundTag", []string{"dns-remote"})
	if china {
		local := server(cfg.Direct, "dns-cn")
		local.SkipFallback = true
		local.Domains = conf.StringList{"geosite:cn"}
		d.Servers = append(d.Servers, local)
		add("direct", "inboundTag", []string{"dns-cn"})
	}
	add("dns", "port", 53)
	ips := []string{"geoip:private"}
	if china {
		add("direct", "domain", []string{"geosite:cn"})
		ips = append(ips, "geoip:cn")
	}
	add("direct", "ip", ips)
	add("proxy", "network", "tcp,udp")
	return d, r
}

func (e *engine) routing(china bool) error { return e.routingWith(china, defaultDNS()) }

func (e *engine) routingWith(china bool, cfg DNSSettings) error {
	d, r := routesWith(china, cfg)
	dc, err := d.Build()
	if err != nil {
		return err
	}
	client, err := dns.New(e.Ctx, dc, e.Dispatcher, nil)
	if err != nil {
		return err
	}
	e.DNS = client
	e.AddComponents(client)
	rc, err := r.Build()
	if err != nil {
		return err
	}
	if err = e.Router.Init(e.Ctx, rc, e.DNS, e.Outbound, nil); err != nil {
		return err
	}
	return nil
}

func (e *engine) builtin(tag, protocol string, settings fields) error {
	cfg, err := buildOutbound(fields{"protocol": protocol, "settings": settings})
	if err != nil {
		return err
	}
	return e.addExit(tag, exit{native: cfg}, true)
}
