package kernel

import (
	"context"
	"encoding/json"
	"net"
	"net/http"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/miekg/dns"
	dt "github.com/xtls/xray-core/app/dns/types"
	"github.com/xtls/xray-core/app/outbound"
	route "github.com/xtls/xray-core/app/router/session"
	"github.com/xtls/xray-core/common/buf"
	"github.com/xtls/xray-core/common/geodata"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/net/cnc"
	"github.com/xtls/xray-core/common/session"
	"google.golang.org/protobuf/proto"
)

const simple = `{"type":"socks5","server":"203.0.113.1","port":1080}`

func TestSession(t *testing.T) {
	s := NewSession(nil)
	defer s.Stop()
	for _, cn := range []bool{false, true} {
		runtime.GC()
		var a, b runtime.MemStats
		runtime.ReadMemStats(&a)
		o, _ := json.Marshal(options{TunFd: -1, BypassChina: cn})
		if err := s.Start(simple, string(o)); err != nil {
			t.Fatal(err)
		}
		runtime.GC()
		runtime.ReadMemStats(&b)
		t.Logf("cn=%t heap delta %d KiB, allocated %d KiB", cn, (int64(b.HeapAlloc)-int64(a.HeapAlloc))/1024, (b.TotalAlloc-a.TotalAlloc)/1024)
		if !s.Running() {
			t.Fatal("stopped early")
		}
		s.Stop()
		if s.Running() {
			t.Fatal("still running")
		}
	}
}

type stoppedFunc func()

func (f stoppedFunc) Stopped() { f() }

func TestLifecycle(t *testing.T) {
	var s *Session
	calls := make(chan struct{}, 8)
	s = NewSession(stoppedFunc(func() {
		s.Stop()
		calls <- struct{}{}
	}))
	defer s.Stop()
	check(t, s.Start(simple, "{}"))
	r := s.current
	r.Stats.GetCounter("outbound>>>proxy>>>traffic>>>uplink").Add(42)
	r.Stats.GetCounter("outbound>>>direct>>>traffic>>>downlink").Add(12)
	if *s.Traffic() != (Traffic{Up: 42}) || *s.Traffic() != (Traffic{}) {
		t.Fatal("delta")
	}
	check(t, r.Close())
	select {
	case <-calls:
	case <-time.After(2 * time.Second):
		t.Fatal("stopped callback")
	}
	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() {
			if s.Start(simple, "{}") != nil {
				t.Error("start")
			}
			s.Running()
			s.Traffic()
			s.Stop()
		})
	}
	wg.Wait()
	if s.Running() || len(calls) != 0 {
		t.Fatal("unexpected callback or running")
	}
}

type cancelResult struct {
	p *Test
	n int
}

func (l *cancelResult) Result(_ string, ms int32) { l.n++; l.p.Cancel() }
func TestCancelDelays(t *testing.T) {
	p := NewTest()
	l := &cancelResult{p: p}
	if err := p.Delays("["+strings.Repeat("{},", 199)+"{}]", "", 8, 500, l); err != canceled || l.n != 1 {
		t.Fatal(err, l.n)
	}
	d := delays{}
	check(t, p.Delays(`[{"id":"invalid"}]`, "", 1, 500, d))
	if d["invalid"] != -1 {
		t.Fatal("reuse")
	}
}

func TestMetadata(t *testing.T) {
	h := http.Header{}
	h.Set("Content-Disposition", "attachment; filename=plain; filename*=UTF-8''%E6%B5%8B%E8%AF%95")
	h.Set("Subscription-Userinfo", "download = 12; upload=1;total=100; expire=1800000000")
	if *metadata(h) != (Download{Name: "测试", Used: 13, Total: 100, Expires: 1800000000}) {
		t.Fatal("userinfo")
	}
	h.Set("Profile-Title", "base64:YWJj")
	for _, s := range []string{"upload=1;download=9223372036854775807; total=-2; expire=9223372036854775807", "upload=3;upload=1;download=2;total=18446744073709551616", "upload=-2;expire=-3"} {
		h.Set("Subscription-Userinfo", s)
		if *metadata(h) != (Download{Name: "abc", Used: -1, Total: -1, Expires: -1}) {
			t.Fatal("untrusted values")
		}
	}
	a, _ := request(t.Context(), "https://example.com", true)
	b, _ := request(t.Context(), "http://example.com", false)
	if redirect(b, []*http.Request{a}) == nil {
		t.Fatal("downgrade")
	}
	if _, err := request(t.Context(), "http://example.com", true); err == nil {
		t.Fatal("https only")
	}
}

// 代替两个真实出口，经过 Xray 的 DNS、路由和分发器，不访问网络。
type dnsFixture struct {
	outbound.Handler
	tag  string
	seen chan string
}

func (f dnsFixture) Tag() string  { return f.tag }
func (f dnsFixture) Start() error { return nil }
func (f dnsFixture) Close() error { return nil }
func (f dnsFixture) Dispatch(ctx context.Context, l *buf.Link) {
	c := &dns.Conn{Conn: cnc.NewConnection(cnc.ConnectionInputMulti(l.Writer), cnc.ConnectionOutputMulti(l.Reader))}
	defer c.Close()
	msg, err := c.ReadMsg()
	if err != nil || len(msg.Question) != 1 || msg.Question[0].Qtype != dns.TypeA {
		return
	}
	f.seen <- f.tag + " " + target(ctx).String()
	reply := new(dns.Msg).SetReply(msg)
	reply.Answer = []dns.RR{&dns.A{Hdr: dns.RR_Header{Name: msg.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 60}, A: net.IPv4(203, 0, 113, 7)}}
	c.WriteMsg(reply)
}

func TestRoutesAndDNS(t *testing.T) {
	data, err := assets.ReadFile("data/geosite.dat")
	check(t, err)
	var sites geodata.GeoSiteList
	check(t, proto.Unmarshal(data, &sites))
	var cn string
	for _, d := range sites.Entry[0].Domain {
		if d.Type == geodata.Domain_Domain {
			cn = "example." + d.Value
			break
		}
	}
	if cn == "" {
		t.Fatal("CN")
	}
	for _, bypass := range []bool{false, true} {
		e := newEngine(t.Context())
		defer e.Close()
		check(t, e.routing(bypass))
		seen := make(chan string, 8)
		for _, tag := range []string{"proxy", "direct"} {
			check(t, e.Outbound.AddHandler(e.Ctx, dnsFixture{tag: tag, seen: seen}))
		}
		check(t, e.builtin("dns", "dns", fields{}))
		check(t, e.Start())
		china := "proxy"
		if bypass {
			china = "direct"
		}
		for _, row := range []struct {
			ip, domain string
			port       xnet.Port
			want       string
		}{
			{"127.0.0.1", "", 53, "dns"}, {"127.0.0.1", "", 80, "direct"}, {"1.1.1.1", "example.com", 443, "proxy"}, {"1.1.1.1", cn, 443, china}, {"223.5.5.5", "", 80, china},
		} {
			ob := &session.Outbound{Target: xnet.TCPDestination(xnet.ParseAddress(row.ip), row.port)}
			if row.domain != "" {
				ob.RouteTarget = xnet.TCPDestination(xnet.DomainAddress(row.domain), row.port)
			}
			rule, err := e.Router.PickRoute(&route.Context{Ctx: e.Ctx, Outbound: ob})
			check(t, err)
			if rule.GetOutboundTag() != row.want {
				t.Errorf("route %v want %s", rule.GetOutboundTag(), row.want)
			}
		}
		for _, host := range []string{"example.com", cn} {
			ctx, cancel := context.WithTimeout(e.Ctx, 2*time.Second)
			ips, _, err := e.DNS.LookupIP(ctx, host, dt.IPOption{IPv4Enable: true, IPv6Enable: true})
			cancel()
			check(t, err)
			want := "proxy tcp:1.1.1.1:53"
			if bypass && host == cn {
				want = "direct tcp:223.5.5.5:53"
			}
			if got := <-seen; got != want || len(ips) != 1 || ips[0].String() != "203.0.113.7" {
				t.Fatalf("DNS got %s want %s", got, want)
			}
		}
		ctx, cancel := context.WithTimeout(e.Ctx, 2*time.Second)
		link, err := e.Dispatcher.Dispatch(ctx, xnet.UDPDestination(xnet.LocalHostIP, 53))
		check(t, err)
		for _, qt := range []uint16{dns.TypeA, dns.TypeAAAA, dns.TypeHTTPS} {
			msg, err := new(dns.Msg).SetQuestion("dns.example.com.", qt).Pack()
			check(t, err)
			check(t, link.Writer.WriteMultiBuffer(buf.MultiBuffer{buf.FromBytes(msg)}))
			reply, err := link.Reader.(buf.TimeoutReader).ReadMultiBufferTimeout(time.Second)
			check(t, err)
			var response dns.Msg
			check(t, response.Unpack(reply[0].Bytes()))
			buf.ReleaseMulti(reply)
			if qt == dns.TypeA {
				if len(response.Answer) != 1 || len(seen) != 1 || <-seen != "proxy tcp:1.1.1.1:53" {
					t.Fatal("intercept")
				}
			} else if len(response.Answer) != 0 || len(seen) != 0 {
				t.Fatal("unexpected upstream query")
			}
		}
		cancel()
		abort(link)

	}
}
