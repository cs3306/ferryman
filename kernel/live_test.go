package kernel

import (
	"compress/gzip"
	"context"
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/nat"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/listener/anytls"
	lc "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/tuic"
	"github.com/xtls/reality"
	"github.com/xtls/xray-core/common/buf"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/common/session"
	"github.com/xtls/xray-core/proxy"
	"github.com/xtls/xray-core/proxy/hysteria"
	"github.com/xtls/xray-core/proxy/shadowsocks"
	"github.com/xtls/xray-core/proxy/trojan"
	vl "github.com/xtls/xray-core/proxy/vless/inbound"
	vm "github.com/xtls/xray-core/proxy/vmess/inbound"
	"google.golang.org/protobuf/proto"
)

func check(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func liveCertificate(t *testing.T) (string, string, string) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	check(t, err)
	cert := &x509.Certificate{SerialNumber: big.NewInt(1), DNSNames: []string{"example.com"}, IPAddresses: []net.IP{net.ParseIP("127.0.0.1")}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, cert, cert, &key.PublicKey, key)
	check(t, err)
	priv, err := x509.MarshalECPrivateKey(key)
	check(t, err)
	pin := sha256.Sum256(der)
	return string(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})), string(pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: priv})), hex.EncodeToString(pin[:])
}

func liveInbound(ctx context.Context, msg *serial.TypedMessage) (p proxy.Inbound, c proto.Message, err error) {
	c, err = msg.GetInstance()
	if err != nil {
		return
	}
	switch v := c.(type) {
	case *vl.Config:
		p, err = vl.New(ctx, v)
	case *vm.Config:
		p, err = vm.New(ctx, v)
	case *trojan.ServerConfig:
		p, err = trojan.NewServer(ctx, v)
	case *shadowsocks.ServerConfig:
		p, err = shadowsocks.NewServer(ctx, v)
	case *hysteria.ServerConfig:
		p, err = hysteria.NewServer(ctx, v)
	default:
		err = invalid
	}
	return
}

func freePort(t *testing.T) int {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	check(t, err)
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}
func localServer(t *testing.T, protocol string, settings, stream fields) string {
	e := newEngine(context.Background())
	t.Cleanup(func() { e.Close() })
	check(t, e.builtin("target", "freedom", fields{"firewall": []fields{{"action": "allow", "ip": []string{"127.0.0.1"}}, {"action": "block"}}}))
	e.AddComponents(e.Inbound)
	port := freePort(t)
	check(t, e.addEntry(fields{"protocol": protocol, "listen": "127.0.0.1", "port": port, "settings": settings, "streamSettings": stream}, liveInbound))
	check(t, e.Start())
	return "127.0.0.1:" + strconv.Itoa(port)
}

// 只转发给测试进程的回环目标。
type localTunnel struct{ table C.NatTable }

func (t localTunnel) NatTable() C.NatTable { return t.table }
func (localTunnel) HandleTCPConn(c net.Conn, m *C.Metadata) {
	defer c.Close()
	if !m.DstIP.IsLoopback() {
		return
	}
	out, err := net.DialTimeout("tcp", m.RemoteAddress(), time.Second)
	if err != nil {
		return
	}
	defer out.Close()
	go func() { io.Copy(out, c); out.Close() }()
	io.Copy(c, out)
}
func (localTunnel) HandleUDPPacket(p C.UDPPacket, m *C.Metadata) {
	go func() {
		defer p.Drop()
		if !m.DstIP.IsLoopback() {
			return
		}
		dest := m.UDPAddr()
		c, err := net.DialUDP("udp", nil, dest)
		if err != nil {
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(2 * time.Second))
		if _, err = c.Write(p.Data()); err != nil {
			return
		}
		b := make([]byte, 2048)
		if n, err := c.Read(b); err == nil {
			p.WriteBack(b[:n], dest)
		}
	}()
}

func udpEcho(t *testing.T) xnet.Destination {
	c, err := net.ListenPacket("udp4", "127.0.0.1:0")
	check(t, err)
	t.Cleanup(func() { c.Close() })
	go func() {
		var b [2048]byte
		for {
			n, addr, err := c.ReadFrom(b[:])
			if err != nil {
				return
			}
			c.WriteTo(b[:n], addr)
		}
	}()
	return xnet.DestinationFromAddr(c.LocalAddr())
}

func testDatagrams(t *testing.T, s *Session, multi bool) {
	dst := udpEcho(t)
	ctx, cancel := context.WithTimeout(s.current.ctx, 5*time.Second)
	defer cancel()
	ctx = session.SetForcedOutboundTagToContext(ctx, "proxy")
	l, err := s.current.Dispatcher.Dispatch(ctx, dst)
	check(t, err)
	defer abort(l)
	destinations := []xnet.Destination{dst}
	if multi {
		destinations = append(destinations, udpEcho(t), dst)
	}
	for i, d := range destinations {
		data := "datagram-" + strconv.Itoa(i)
		b := buf.New()
		b.WriteString(data)
		if multi {
			b.UDP = &d
		}
		check(t, l.Writer.WriteMultiBuffer(buf.MultiBuffer{b}))
		reply, err := l.Reader.(buf.TimeoutReader).ReadMultiBufferTimeout(4 * time.Second)
		check(t, err)
		defer buf.ReleaseMulti(reply)
		if len(reply) != 1 || string(reply[0].Bytes()) != data {
			t.Fatal("UDP payload")
		}
		if multi && (reply[0].UDP == nil || reply[0].UDP.Port != d.Port) {
			t.Fatal("UDP endpoint")
		}
	}
}

type delays map[string]int32

func (d delays) Result(id string, ms int32) { d[id] = ms }

func TestLive(t *testing.T) {
	if testing.Short() {
		t.SkipNow()
	}
	cert, key, pin := liveCertificate(t)
	pair, err := tls.X509KeyPair([]byte(cert), []byte(key))
	check(t, err)
	var hits atomic.Int32
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1); io.WriteString(w, "kernel") })
	target := httptest.NewServer(h)
	defer target.Close()
	cover := httptest.NewUnstartedServer(h)
	cover.Config.ErrorLog = log.New(io.Discard, "", 0)
	cover.TLS = &tls.Config{Certificates: []tls.Certificate{pair}, CurvePreferences: []tls.CurveID{tls.X25519MLKEM768, tls.X25519}}
	cover.EnableHTTP2 = true
	cover.StartTLS()
	// 本地自签目标不发额外记录，避免服务端启动时的公网证书探测。
	for i := range 3 {
		key := cover.Listener.Addr().String() + " example.com " + strconv.Itoa(i)
		reality.GlobalPostHandshakeRecordsLens.Store(key, []int{})
		defer reality.GlobalPostHandshakeRecordsLens.Delete(key)
	}
	defer cover.Close()
	password := "local-test"
	users := []fields{{"id": uuid}}
	for _, protocol := range []string{"VLESS-Reality", "VLESS-ws-tls", "VMess", "Trojan", "Shadowsocks", "Hysteria2", "TUIC", "AnyTLS"} {
		t.Run(protocol, func(t *testing.T) {
			stream := fields{"security": "tls", "tlsSettings": fields{"certificates": []fields{{"certificate": strings.Split(cert, "\n"), "key": strings.Split(key, "\n")}}}}
			var link string
			switch protocol {
			case "VLESS-Reality":
				k, err := ecdh.X25519().GenerateKey(rand.Reader)
				check(t, err)
				enc := base64.RawURLEncoding.EncodeToString
				stream = fields{"security": "reality", "realitySettings": fields{"target": cover.Listener.Addr().String(), "serverNames": []string{"example.com"}, "privateKey": enc(k.Bytes()), "shortIds": []string{"1234"}}}
				endpoint := localServer(t, "vless", fields{"decryption": "none", "users": users}, stream)
				link = "vless://" + uuid + "@" + endpoint + "?security=reality&fp=chrome&sni=example.com&sid=1234&pbk=" + enc(k.PublicKey().Bytes())
			case "VLESS-ws-tls":
				stream["network"] = "ws"
				stream["wsSettings"] = fields{"path": "/test"}
				endpoint := localServer(t, "vless", fields{"decryption": "none", "users": users}, stream)
				link = "vless://" + uuid + "@" + endpoint + "?security=tls&type=ws&path=%2Ftest&sni=example.com&pcs=" + pin
			case "VMess":
				link = "vmess://" + uuid + "@" + localServer(t, "vmess", fields{"users": users}, nil)
			case "Trojan":
				link = "trojan://" + password + "@" + localServer(t, "trojan", fields{"users": []fields{{"password": password}}}, stream) + "?sni=example.com&pcs=" + pin
			case "Shadowsocks":
				link = "ss://aes-128-gcm:" + password + "@" + localServer(t, "shadowsocks", fields{"method": "aes-128-gcm", "password": password, "network": "tcp,udp"}, nil)
			case "Hysteria2":
				stream["network"] = "hysteria"
				stream["finalmask"] = fields{"udp": []fields{{"type": "salamander", "settings": fields{"password": "obfs"}}}}
				stream["hysteriaSettings"] = fields{"version": 2, "auth": password}
				endpoint := localServer(t, "hysteria", fields{"version": 2, "users": []fields{{"auth": password}}}, stream)
				link = "hy2://" + password + "@" + endpoint + "?sni=example.com&obfs=salamander&obfs-password=obfs&pinSHA256=" + pin
			case "TUIC":
				l, err := tuic.New(lc.TuicServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{uuid: password}}, &net.ListenConfig{}, localTunnel{nat.New()})
				check(t, err)
				defer l.Close()
				link = "tuic://" + uuid + ":" + password + "@" + l.AddrList()[0].String() + "?allow_insecure=1&sni=example.com"
			case "AnyTLS":
				l, err := anytls.New(lc.AnyTLSServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"local": password}}, &net.ListenConfig{}, localTunnel{nat.New()})
				check(t, err)
				defer l.Close()
				link = "anytls://" + password + "@" + l.AddrList()[0].String() + "?insecure=1&sni=example.com"
			}
			p := readOne(t, link).fields()
			raw, _ := json.Marshal(p)
			s := NewSession(nil)
			check(t, s.Start(string(raw), `{"tunFd":-1}`))
			defer s.Stop()
			before := hits.Load()
			_, err := s.Delay(target.URL, 5000)
			check(t, err)
			if hits.Load()-before != 2 {
				t.Fatal("warm request")
			}
			d, err := s.Fetch(target.URL, "kernel")
			check(t, err)
			if d.Body != "kernel" {
				t.Fatal("response")
			}
			if v := s.Traffic(); v.Up == 0 || v.Down == 0 {
				t.Fatal("missing traffic")
			}
			testDatagrams(t, s, slices.Contains([]string{"TUIC", "AnyTLS"}, protocol))
			// 原生传输的计数在底层读写返回时更新，回包可能先到。
			var bytes Traffic
			until := time.Now().Add(time.Second)
			for bytes.Up == 0 || bytes.Down == 0 {
				v := s.Traffic()
				bytes.Up += v.Up
				bytes.Down += v.Down
				if time.Now().After(until) {
					t.Fatalf("UDP traffic %+v", bytes)
				}
				if bytes.Up == 0 || bytes.Down == 0 {
					time.Sleep(time.Millisecond)
				}
			}
			nodes, _ := json.Marshal([]fields{{"id": "bad", "proxy": fields{}}, {"id": "ok", "proxy": p}})
			results := delays{}
			check(t, NewTest().Delays(string(nodes), target.URL, 2, 5000, results))
			if len(results) != 2 || results["bad"] != -1 || results["ok"] < 0 {
				t.Fatal("probe isolation")
			}
			if !s.Running() {
				t.Fatal("session lost")
			}
		})
	}
}

func TestLiveDownload(t *testing.T) {
	if testing.Short() {
		t.SkipNow()
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.UserAgent() != "app" {
			w.WriteHeader(400)
			return
		}
		switch r.URL.Path {
		case "/status":
			w.WriteHeader(403)
		case "/0", "/large":
			w.Header().Set("Content-Encoding", "gzip")
			w.Header().Set("Profile-Title", "base64:YWJj")
			zw := gzip.NewWriter(w)
			defer zw.Close()
			if r.URL.Path == "/0" {
				io.WriteString(zw, "subscription")
				return
			}
			block := make([]byte, 64<<10)
			for range maxBody/len(block) + 1 {
				if _, err := zw.Write(block); err != nil {
					return
				}
			}
		default:
			i, _ := strconv.Atoi(r.URL.Path[1:])
			http.Redirect(w, r, "/"+strconv.Itoa(i-1), 302)
		}
	}))
	defer server.Close()
	d, err := Fetch(server.URL+"/5", "app")
	check(t, err)
	if d.Body != "subscription" || d.Name != "abc" {
		t.Fatal("download")
	}
	for path, want := range map[string]string{"6": "unreachable", "status": "status:403", "large": "too-large"} {
		if _, err := Fetch(server.URL+"/"+path, "app"); err == nil || err.Error() != want {
			t.Error("download", path, err)
		}
	}
}

func TestLiveMixedAndStop(t *testing.T) {
	if testing.Short() {
		t.SkipNow()
	}
	var hits atomic.Int32
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { hits.Add(1); io.WriteString(w, "ok") }))
	defer target.Close()
	stall, err := net.Listen("tcp4", "127.0.0.1:0")
	check(t, err)
	defer stall.Close()
	p := readOne(t, "anytls://pw@"+stall.Addr().String()+"?insecure=1")
	raw := []byte(p.Proxy)
	port := strconv.Itoa(freePort(t))
	s := NewSession(nil)
	defer s.Stop()
	check(t, s.Start(string(raw), `{"proxyPort":`+port+`}`))
	for _, scheme := range []string{"http", "socks5"} {
		u, _ := url.Parse(scheme + "://127.0.0.1:" + port)
		tr := &http.Transport{Proxy: http.ProxyURL(u), DisableKeepAlives: true}
		c := &http.Client{Transport: tr, Timeout: 2 * time.Second}
		res, err := c.Get(target.URL)
		check(t, err)
		b, err := io.ReadAll(res.Body)
		res.Body.Close()
		check(t, err)
		if string(b) != "ok" {
			t.Fatal("mixed", scheme)
		}
	}
	if *s.Traffic() != (Traffic{}) {
		t.Fatal("counted direct traffic")
	}
	path := filepath.Join(t.TempDir(), "pkg.part")
	done := make(chan error, 4)
	go func() { _, err := s.Fetch(target.URL, "app"); done <- err }()
	go func() { _, err := s.Save(NewTest(), target.URL, path, 2, nil); done <- err }()
	go func() { _, err := s.Delay(target.URL, 15000); done <- err }()
	go func() { _, err := s.Get("https://example.com", 4096); done <- err }()
	stall.(*net.TCPListener).SetDeadline(time.Now().Add(3 * time.Second))
	c, err := stall.Accept()
	check(t, err)
	defer c.Close()
	time.Sleep(50 * time.Millisecond)
	begin := time.Now()
	s.Stop()
	for range cap(done) {
		select {
		case err := <-done:
			if err != canceled {
				t.Errorf("want canceled, got %v", err)
			}
		case <-time.After(time.Second):
			t.Fatal("blocked")
		}
	}
	if time.Since(begin) > time.Second || hits.Load() != 2 {
		t.Fatal("timeout or bypass")
	}
	c.SetReadDeadline(time.Now().Add(time.Second))
	if _, err := io.Copy(io.Discard, c); err != nil {
		t.Error("socket not closed", err)
	}
	check(t, s.Start(simple, "{}"))
}

type bandwidthResult struct {
	bytes, elapsed, down, up int64
	stop                     *Test
}

func (r *bandwidthResult) Progress(bytes, ms int64) {
	r.bytes, r.elapsed = bytes, ms
	if r.stop != nil {
		r.stop.Cancel()
	}
}
func (r *bandwidthResult) Traffic(d, u int64) { r.down += d; r.up += u }

var testTLS struct {
	sync.Once
	pair tls.Certificate
}

func localTLS(t *testing.T) *tls.Config {
	t.Helper()
	testTLS.Do(func() {
		cert, key, _ := liveCertificate(t)
		pair, err := tls.X509KeyPair([]byte(cert), []byte(key))
		check(t, err)
		testTLS.pair = pair
		roots := x509.NewCertPool()
		roots.AppendCertsFromPEM([]byte(cert))
		// 只有当前离线测试进程信任本次生成的证书。
		t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",x509usefallbackroots=1")
		x509.SetFallbackRoots(roots)
	})
	return &tls.Config{Certificates: []tls.Certificate{testTLS.pair}}
}

func TestLiveHTTPS(t *testing.T) {
	if testing.Short() {
		t.SkipNow()
	}
	target := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/redirect" {
			http.Redirect(w, r, "/", 302)
			return
		}
		io.WriteString(w, "kernel")
		if r.URL.Path == "/stall" {
			w.(http.Flusher).Flush()
			select {
			case <-r.Context().Done():
			case <-time.After(3 * time.Second):
			}
		}
	}))
	target.TLS = localTLS(t)
	target.StartTLS()
	defer target.Close()
	addr := localServer(t, "shadowsocks", fields{"method": "aes-128-gcm", "password": "pw", "network": "tcp,udp"}, nil)
	raw := []byte(readOne(t, "ss://aes-128-gcm:pw@"+addr).Proxy)
	s := NewSession(nil)
	check(t, s.Start(string(raw), "{}"))
	defer s.Stop()
	body, err := s.Get(target.URL, 6)
	check(t, err)
	if body != "kernel" {
		t.Fatal("body")
	}
	if _, err = s.Get(target.URL, 5); err != tooLarge {
		t.Fatal("size")
	}
	if _, err = s.Get(target.URL+"/redirect", 42); err != unreachable {
		t.Fatal("redirect")
	}
	p := NewTest()
	r := &bandwidthResult{}
	check(t, p.Bandwidth(string(raw), target.URL+"/stall", 300, r))
	if r.bytes != 6 || r.elapsed != 300 || r.down == 0 || r.up == 0 {
		t.Fatalf("bandwidth %+v", r)
	}
	r.stop = p
	if err = p.Bandwidth(string(raw), target.URL+"/stall", 3000, r); err != canceled {
		t.Fatal("cancel", err)
	}
}

func TestLiveBatch(t *testing.T) {
	if testing.Short() {
		t.SkipNow()
	}
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) }))
	defer target.Close()
	addr := localServer(t, "vmess", fields{"users": []fields{{"id": uuid}}}, nil)
	p := json.RawMessage(readOne(t, "vmess://"+uuid+"@"+addr).Proxy)
	rows := []fields{{"id": "broken", "proxy": fields{"type": "tuic", "port": -1}}}
	for i := range 120 {
		rows = append(rows, fields{"id": strconv.Itoa(i), "proxy": p})
	}
	raw, _ := json.Marshal(rows)
	got := delays{}
	check(t, NewTest().Delays(string(raw), target.URL, 16, 5000, got))
	if len(got) != len(rows) || got["broken"] != -1 {
		t.Fatal("incomplete batch")
	}
	for i := range 120 {
		if got[strconv.Itoa(i)] < 0 {
			t.Fatalf("node %d", i)
		}
	}
}
