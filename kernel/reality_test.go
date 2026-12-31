package kernel

import (
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	mnet "github.com/metacubex/mihomo/common/net"
	"github.com/metacubex/mihomo/component/nat"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/listener/sing"
	"github.com/metacubex/mihomo/listener/sing_vless"
	M "github.com/metacubex/sing/common/metadata"
	utls "github.com/metacubex/utls"
)

func realityNode(port int, key string) fields {
	return fields{
		"type": "vless", "uuid": uuid, "server": "127.0.0.1", "port": port, "sni": "example.com",
		"client-fingerprint": "ios", "skip-cert-verify": true,
		"reality-opts": fields{"public-key": key, "short-id": "1234", "spider-x": "/?r=10000"},
	}
}

func TestRealityOptions(t *testing.T) {
	for _, fp := range []any{"ios", "edge", "qq", "android", "360", 360, "randomized", "unsafe", "unknown", ""} {
		for _, mlkem := range []bool{true, false} {
			p := realityNode(443, testKey)
			p["client-fingerprint"] = fp
			obj(p["reality-opts"])["support-x25519mlkem768"] = mlkem
			x, err := prepare(p)
			check(t, err)
			if x.native == nil || p["client-fingerprint"] != "chrome" || p["skip-cert-verify"] != nil {
				t.Fatal("native Reality options")
			}
			for _, modern := range []bool{true, false} {
				opts := borrowOptions(p, modern)
				r := obj(opts["reality-opts"])
				if opts["client-fingerprint"] != "chrome" || r["support-x25519mlkem768"] != modern || r["spider-x"] != nil {
					t.Fatal("borrowed Reality options")
				}
			}
		}
	}
	p := realityNode(443, testKey)
	obj(p["reality-opts"])["mldsa65-verify"] = base64.RawURLEncoding.EncodeToString(make([]byte, 1952))
	x, err := prepare(p)
	check(t, err)
	if x.native == nil || borrowOptions(p, false) != nil {
		t.Fatal("lost ML-DSA verification")
	}
	p["packet-addr"] = true
	if _, err := prepare(p); err == nil {
		t.Fatal("borrowed without verification")
	}
	p = realityNode(443, testKey)
	p["network"], p["grpc-opts"] = "grpc", fields{"mode": "multi"}
	x, err = prepare(p)
	check(t, err)
	if x.native == nil || borrowOptions(p, false) != nil {
		t.Fatal("borrowed unsupported transport")
	}
}

func listenReality(t *testing.T, handle func(net.Conn)) int {
	t.Helper()
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	check(t, err)
	var wg sync.WaitGroup
	wg.Go(func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			wg.Go(func() {
				defer c.Close()
				c.SetDeadline(time.Now().Add(10 * time.Second))
				handle(c)
			})
		}
	})
	t.Cleanup(func() {
		l.Close()
		done := make(chan struct{})
		go func() { wg.Wait(); close(done) }()
		select {
		case <-done:
		case <-time.After(time.Second):
			t.Error("Reality connections still open")
		}
	})
	return l.Addr().(*net.TCPAddr).Port
}

type realityServer struct {
	node           fields
	modern, legacy atomic.Int32
	drop           atomic.Bool
	closeModern    atomic.Bool
}

// 只让指定版本的 ClientHello 进入 Reality，其余交给本地 HTTPS 站。
func serveReality(t *testing.T, acceptModern, acceptLegacy bool) *realityServer {
	conf := localTLS(t)
	conf.CurvePreferences = []tls.CurveID{tls.X25519MLKEM768, tls.X25519}
	cover := httptest.NewUnstartedServer(http.NotFoundHandler())
	cover.Config.ErrorLog = log.New(io.Discard, "", 0)
	cover.EnableHTTP2 = true
	cover.TLS = conf
	cover.StartTLS()
	t.Cleanup(cover.Close)
	key, err := ecdh.X25519().GenerateKey(rand.Reader)
	check(t, err)
	cfg := &utls.RealityConfig{
		DialContext: (&net.Dialer{Timeout: time.Second}).DialContext,
		Type:        "tcp", Dest: cover.Listener.Addr().String(), PrivateKey: key.Bytes(),
		ServerNames: map[string]bool{"example.com": true}, ShortIds: map[[8]byte]bool{{0x12, 0x34}: true},
	}
	cfg.SessionTicketsDisabled = true
	h, err := sing.NewListenerHandler(sing.ListenerConfig{Tunnel: localTunnel{nat.New()}, Type: C.VLESS})
	check(t, err)
	vless := sing_vless.NewService[string](h)
	vless.UpdateUsers([]string{"test"}, []string{uuid}, []string{""})
	s := new(realityServer)
	port := listenReality(t, func(c net.Conn) {
		b := mnet.NewBufferedConn(c)
		header, err := b.Peek(5)
		if err != nil {
			return
		}
		record, err := b.Peek(5 + int(binary.BigEndian.Uint16(header[3:])))
		if err != nil {
			return
		}
		hello := utls.UnmarshalClientHello(record[5:])
		if hello == nil {
			t.Error("invalid ClientHello")
			return
		}
		modern := false
		for _, share := range hello.KeyShares {
			if share.Group == utls.X25519MLKEM768 {
				modern = true
			}
		}
		if modern {
			s.modern.Add(1)
		} else {
			s.legacy.Add(1)
		}
		if s.drop.Load() || modern && s.closeModern.Load() {
			return
		}
		if modern && !acceptModern || !modern && !acceptLegacy {
			io.Copy(io.Discard, tls.Server(b, cover.TLS))
			return
		}
		client, err := utls.RealityServer(t.Context(), b, cfg)
		if err == nil {
			vless.NewConnection(t.Context(), client, M.Metadata{Source: M.SocksaddrFromNet(c.RemoteAddr())})
		}
	})
	s.node = realityNode(port, base64.RawURLEncoding.EncodeToString(key.PublicKey().Bytes()))
	return s
}

func realitySession(t *testing.T, p fields) (*Session, *realityExit) {
	t.Helper()
	raw, err := json.Marshal(p)
	check(t, err)
	s := NewSession(nil)
	check(t, s.Start(string(raw), "{}"))
	t.Cleanup(s.Stop)
	return s, s.current.Outbound.GetHandler("proxy").(*guarded).reality
}

func TestRealityDispatch(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) }))
	defer web.Close()
	for _, row := range []struct {
		name                     string
		modern, borrowed, closes bool
	}{
		{"native", true, false, false}, {"legacy", false, false, false}, {"legacy-closes", false, false, true},
		{"borrowed", true, true, false}, {"borrowed-legacy", false, true, false},
	} {
		t.Run(row.name, func(t *testing.T) {
			server := serveReality(t, row.modern, !row.modern)
			server.closeModern.Store(row.closes)
			server.node["packet-addr"] = row.borrowed
			obj(server.node["reality-opts"])["support-x25519mlkem768"] = !row.modern
			s, r := realitySession(t, server.node)
			_, borrowed := r.primary.(*bridge)
			if borrowed != row.borrowed || r.config.Fingerprint != "chrome" || r.legacy.adapter != nil {
				t.Fatal("wrong primary or eager construction")
			}
			const count = 6
			var wg sync.WaitGroup
			for range count {
				wg.Go(func() {
					if ms, err := s.Delay(web.URL, 3000); err != nil || ms < 0 {
						t.Errorf("delay %d %v", ms, err)
					}
				})
			}
			wg.Wait()
			if _, err := s.Fetch(web.URL, "test"); err != nil {
				t.Error(err)
			}
			modern, legacy := server.modern.Load(), server.legacy.Load()
			// 认新式握手的多一次探测，老服务端多两次。
			if row.modern && (modern != count+2 || legacy != 0) || !row.modern && (modern != 1 || legacy != count+2) {
				t.Errorf("handshakes %d modern %d legacy", modern, legacy)
			}
			if (r.legacy.adapter != nil) == row.modern || s.Traffic().Down == 0 {
				t.Error("wrong exit or counters")
			}
		})
	}
}

func TestRealityRefused(t *testing.T) {
	server := serveReality(t, false, false)
	const target = "http://127.0.0.1:1/"
	s, _ := realitySession(t, server.node)
	if ms, err := s.Delay(target, 3000); ms != -2 || err != nil {
		t.Fatalf("delay %d %v", ms, err)
	}
	rows, _ := json.Marshal([]fields{{"id": "test", "proxy": server.node}})
	got := delays{}
	check(t, NewTest().Delays(string(rows), target, 1, 3000, got))
	if got["test"] != -2 || server.modern.Load() != 2 || server.legacy.Load() != 2 {
		t.Fatal("expected both versions in each engine")
	}
	obj(server.node["reality-opts"])["mldsa65-verify"] = base64.RawURLEncoding.EncodeToString(make([]byte, 1952))
	s, r := realitySession(t, server.node)
	if r.legacyOptions != nil || len(r.config.Mldsa65Verify) != 1952 {
		t.Fatal("ML-DSA configuration")
	}
	if ms, err := s.Delay(target, 1000); ms != -2 || err != nil || r.result != unknown || server.legacy.Load() != 2 {
		t.Fatalf("native only %d %v", ms, err)
	}
}

func TestRealityUnreachable(t *testing.T) {
	p := realityNode(freePort(t), testKey)
	p["packet-addr"] = true
	s, r := realitySession(t, p)
	for range 2 {
		if ms, err := s.Delay("http://127.0.0.1:1/", 1500); ms != -1 || err != unreachable || r.result != unknown {
			t.Fatalf("unreachable %d %v", ms, err)
		}
	}
}

func TestRealityRetry(t *testing.T) {
	server := serveReality(t, true, false)
	server.node["packet-addr"] = true
	s, r := realitySession(t, server.node)
	web := httptest.NewServer(http.NotFoundHandler())
	defer web.Close()
	server.drop.Store(true)
	if ms, err := s.Delay(web.URL, 2000); ms != -1 || err != unreachable || r.result != unknown || server.modern.Load() != 4 {
		t.Fatalf("interrupted handshake %d %v", ms, err)
	}
	server.drop.Store(false)
	if ms, err := s.Delay(web.URL, 2000); ms != -1 || err != unreachable || r.result != accepted || server.legacy.Load() != 2 {
		t.Fatalf("HTTP failure %d %v", ms, err)
	}
}

func TestRealityStopLegacy(t *testing.T) {
	server := serveReality(t, false, true)
	s, r := realitySession(t, server.node)
	started := make(chan struct{})
	ended := make(chan struct{})
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		defer close(ended)
		close(started)
		<-req.Context().Done()
	}))
	defer web.Close()
	defer web.CloseClientConnections()
	done := make(chan error, 1)
	go func() { _, err := s.Fetch(web.URL, "test"); done <- err }()
	select {
	case <-started:
	case <-time.After(2 * time.Second):
		t.Fatal("legacy connection did not start")
	}
	s.Stop()
	select {
	case err := <-done:
		if err != canceled || !r.closed || r.legacy.adapter == nil {
			t.Fatal("legacy exit did not close")
		}
	case <-time.After(time.Second):
		t.Fatal("legacy request did not stop")
	}
	select {
	case <-ended:
	case <-time.After(time.Second):
		t.Fatal("legacy connection still open")
	}
}

func TestRealityCancel(t *testing.T) {
	started := make(chan struct{}, 4)
	port := listenReality(t, func(c net.Conn) {
		var b [5]byte
		if _, err := io.ReadFull(c, b[:]); err == nil {
			started <- struct{}{}
			io.Copy(io.Discard, c)
		}
	})
	s, r := realitySession(t, realityNode(port, testKey))
	for i := range 2 {
		ctx, cancel := context.WithCancel(t.Context())
		done := make(chan realityResult, 1)
		go func() { done <- r.probe(ctx) }()
		select {
		case <-started:
		case <-time.After(time.Second):
			cancel()
			t.Fatal("no ClientHello")
		}
		waiter, stop := context.WithTimeout(ctx, 50*time.Millisecond)
		if r.probe(waiter) != unknown || waiter.Err() == nil || len(started) != 0 {
			t.Error("waiter opened a connection or did not wait")
		}
		stop()
		if i == 0 {
			cancel()
		} else {
			s.Stop()
			cancel()
		}
		select {
		case result := <-done:
			if result != unknown || r.result != unknown || r.pending != nil {
				t.Fatal("cached cancellation")
			}
		case <-time.After(time.Second):
			t.Fatal("handshake did not stop")
		}
	}
}
