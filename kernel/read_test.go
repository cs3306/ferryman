package kernel

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/url"
	"strings"
	"testing"
)

const uuid = "e203598e-472a-48be-9cfd-87cc5fc3248c"

func readSub(t *testing.T, s string) subscription {
	t.Helper()
	raw, err := Read(s)
	if err != nil {
		t.Fatal(err)
	}
	var sub subscription
	if err = json.Unmarshal([]byte(raw), &sub); err != nil {
		t.Fatal("invalid result")
	}
	return sub
}
func (n node) fields() (p fields) { _ = json.Unmarshal([]byte(n.Proxy), &p); return }
func readOne(t *testing.T, s string) node {
	t.Helper()
	sub := readSub(t, s)
	if len(sub.Nodes) != 1 || sub.Skipped != 0 {
		t.Fatalf("nodes %d skipped %d", len(sub.Nodes), sub.Skipped)
	}
	return sub.Nodes[0]
}

func TestShare(t *testing.T) {
	b64 := base64.RawURLEncoding.EncodeToString
	key := b64([]byte(strings.Repeat("a", 32)))
	pin := strings.Repeat("12", 32)
	v := "vless://" + uuid + "@example.com:443"
	vm := "vmess://" + uuid + "@example.com:8443"
	ss := "ss://" + b64([]byte("aes-256-gcm:a:b")) + "@example.com:80"
	rows := []struct {
		proto, link string
		borrow      bool
	}{
		{"VLESS", v + "?security=tls&type=grpc&serviceName=demo&mode=multi&authority=example.com", false},
		{"VLESS", v + "?security=none&type=tcp", true},
		{"VLESS", v + "?security=tls&type=ws&host=www.example.com&path=%2Fp%3Fed%3D2048", false},
		{"VLESS", v + "?security=tls&type=httpupgrade&path=%2Fgo&host=www.example.com", false},
		{"VLESS", v + "?security=reality&pbk=" + key + "&sni=www.example.com&sid=1234&flow=xtls-rprx-vision", false},
		{"VLESS", v + "?security=tls&type=xhttp&mode=packet-up&path=%2Fa&extra=" + url.QueryEscape(`{"xPaddingBytes":"100-200","noGRPCHeader":true,"xmux":{"maxConcurrency":"4-8"}}`), false},
		{"VMess", vm + "?encryption=aes-128-gcm&security=tls&type=ws", false},
		{"VMess", "vmess://" + b64([]byte(`{"v":"2","ps":"x","add":"example.com","port":"443","id":"`+uuid+`","aid":"0","scy":"auto","net":"grpc","path":"srv","tls":"tls"}`)), false},
		{"Trojan", "trojan://demo%3A01@example.com:443?sni=example.com", false},
		{"Trojan", "trojan://demo@example.com:443?allowInsecure=1", true},
		{"Shadowsocks", ss, false},
		{"Shadowsocks", "ss://" + b64([]byte("aes-128-gcm:pass@[2001:db8::1]:443")), false},
		{"Shadowsocks", "ss://2022-blake3-aes-256-gcm:" + url.QueryEscape(base64.StdEncoding.EncodeToString([]byte(strings.Repeat("z", 32)))) + "@example.com:99", false},
		{"Shadowsocks", ss + "/?plugin=obfs-local%3Bobfs%3Dhttp%3Bobfs-host%3Dexample.com", true},
		{"Shadowsocks", ss + "/?plugin=v2ray-plugin%3Bmode%3Dwebsocket%3Btls%3Bhost%3Dexample.com", true},
		{"ShadowsocksR", "ssr://" + b64([]byte("example.com:443:origin:aes-256-cfb:plain:"+b64([]byte("pw"))+"/?remarks="+b64([]byte("x")))), true},
		{"Hysteria2", "hy2://pw@example.com:8100,8200-8300?obfs=salamander&obfs-password=xyzz&pinSHA256=" + pin, false},
		{"Hysteria2", "hy2://pw@example.com:443?obfs=salamander&obfs-password=abc", true},
		{"Hysteria2", "hy2://pw@example.com:443?obfs=gecko&obfs-password=obfs&up=20&down=100", false},
		{"Hysteria2", "hysteria2://pw@[2001:db8::1]:443?insecure=1", true},
		{"TUIC", "tuic://" + uuid + ":pw@example.com:443?allow_insecure=1&congestion_control=bbr&udp_relay_mode=quic&alpn=h3", true},
		{"AnyTLS", "anytls://a@example.com:123?insecure=true", true},
		{"WireGuard", "wireguard://" + key + "@203.0.113.1:51820?publickey=" + key + "&address=198.51.100.2%2F32&reserved=1,2,3", false},
		{"SOCKS", "socks://user:pass@[2001:db8::2]:123", false},
		{"HTTP", "http://example.com:8080", false},
		{"HTTP", "https://user:pass@example.com", false},
	}
	for _, row := range rows {
		t.Run(row.proto, func(t *testing.T) {
			n := readOne(t, row.link)
			if n.Protocol != row.proto || n.ID == "" {
				t.Fatal("protocol")
			}
			p := n.fields()
			if n.Protocol == "TUIC" && p["skip-cert-verify"] != true {
				t.Fatal("allow_insecure")
			}
			if p["network"] == "xhttp" && obj(obj(p["xhttp-opts"])["extra"])["noGRPCHeader"] != true {
				t.Fatal("extra")
			}
			out, err := prepare(p)
			check(t, err)
			if out.borrowed != nil {
				defer out.borrowed.Close()
			}
			if (out.borrowed != nil) != row.borrow {
				t.Fatal("wrong backend")
			}
		})
	}
}

func TestBadLinks(t *testing.T) {
	key := base64.RawURLEncoding.EncodeToString([]byte(strings.Repeat("k", 32)))
	for _, u := range []string{"https://example.com/profile", "http://example.com", "http://example.com:123/path", "https://example.com:443?sub=1", "https://user@example.com:443", "", "junk"} {
		if _, err := Read(u); err != unrecognized {
			t.Error("recognized ambiguous URL")
		}
	}
	bad := []string{
		"vless://" + uuid + "0@example.com:443", "vless://" + uuid + "@example.com:1?security=reality",
		"vmess://%%%", "vmess://" + uuid + "@example.com:81?type=bogus", "vmess://" + uuid + "@example.com:81?encryption=fake",
		"trojan://example.com:443", "trojan://p@example.com:0", "trojan://p@example.com:443?security=other",
		"ss://bogus:p@example.com:111", "ss://aes-128-gcm:p@example.com:443?plugin=not-a-plugin", "ss://2022-blake3-aes-128-gcm:bad@example.com:44",
		"ssr://broken", "ssr://" + base64.RawStdEncoding.EncodeToString([]byte("example.com:443:invalid:aes-128-cfb:plain:cHc/?")),
		"hy2://example.com:1", "hy2://p@example.com:1?obfs=unknown&obfs-password=p", "hy2://p@example.com:309-12", "hy2://p@example.com:1?pinSHA256=oops&insecure=1",
		"tuic://a:p@example.com:2", "tuic://" + uuid + "@example.com:bad", "tuic://" + uuid + ":p@example.com:2?udp_relay_mode=x",
		"anytls://@example.com:4", "anytls://x@example.com:65536", "anytls://p@example.com:443?allow_insecure=wat",
		"wireguard://bad@example.com:91?address=203.0.113.2", "wireguard://" + key + "@example.com:91?publickey=" + key + "&address=bad",
		"socks://:1", "socks://example.com:0", "socks://user@example.com:22", "http://example.com:99999", "https://a:b@bad:abc",
	}
	for i, b := range bad {
		sub := readSub(t, b+"\nsocks://example.com:1")
		if len(sub.Nodes) != 1 || sub.Skipped != 1 {
			t.Errorf("bad case %d", i)
		}
	}
}
func TestNamesAndBase64(t *testing.T) {
	link := "socks://example.com:1"
	text := link + "#%20%01" + strings.Repeat("字", 150) + "\r\n" + link + "\n" + link + "#other"
	for _, enc := range []*base64.Encoding{nil, base64.StdEncoding, base64.RawStdEncoding, base64.URLEncoding, base64.RawURLEncoding} {
		body := text
		if enc != nil {
			body = enc.EncodeToString([]byte(text))
			body = body[:20] + "\r\n" + body[20:]
		}
		s := readSub(t, body)
		if len(s.Nodes) != 3 || s.Nodes[1].Name != "" || s.Nodes[0].Name != " "+strings.Repeat("字", 127) || s.Nodes[0].ID != s.Nodes[2].ID {
			t.Fatal("name or id")
		}
	}
}
func TestDocuments(t *testing.T) {
	key := base64.StdEncoding.EncodeToString([]byte(strings.Repeat("k", 32)))
	yaml := `proxy-providers:
  a: {url: "https://example.com/not-used"}
rules: [MATCH, any]
proxies:
  - {type: anytls, name: ' x ', server: example.com, port: 443, password: pw, dialer-proxy: p, routing-mark: 8, interface-name: x}
  - {type: anytls, server: example.com, port: 443, password: ok, certificate: /tmp/secret}
  - {type: ss, server: example.com, port: 65537}
  - {type: http, server: 203.0.113.1, port: 80}
  - null`
	sing := `{"outbounds":[{"type":"selector"},{"type":"direct"},{"type":"block"},{"type":"dns"},{"type":"urltest"},
 {"type":"vless","server":"example.com","server_port":443,"uuid":"` + uuid + `","tls":{"enabled":true,"server_name":"example.com"},"transport":{"type":"ws","path":"/x"}},
 {"type":"anytls","server":"example.com","server_port":80,"password":"p","tls":{"enabled":true,"certificate_path":"bad"}},
 {"type":"hysteria2","server":"example.com","server_ports":["8000:8001"],"password":"pw","obfs":{"type":"salamander","password":"hello"}},
 {"type":"unknown"},42],
 "endpoints":[{"type":"wireguard","address":["198.51.100.2/32"],"private_key":"` + key + `","peers":[{"address":"203.0.113.1","port":51820,"public_key":"` + key + `","allowed_ips":["0.0.0.0/0"]}]}]}`
	sip := `{"version":1,"servers":[{"remarks":"n","server":"example.com","server_port":8080,"method":"aes-128-gcm","password":"p"},{},{"server":"example.com","server_port":81,"method":"bad","password":"p"},null]}`
	for _, v := range []struct {
		body  string
		count int
	}{{yaml, 2}, {sing, 3}, {sip, 1}} {
		s := readSub(t, v.body)
		if len(s.Nodes) != v.count || s.Skipped != 3 {
			t.Errorf("format %d: nodes %d skipped %d", v.count, len(s.Nodes), s.Skipped)
		}
		if v.count == 2 && len(s.Nodes) > 0 {
			p := s.Nodes[0].fields()
			if p["dialer-proxy"] != nil || p["routing-mark"] != nil || p["interface-name"] != nil || s.Nodes[0].Name != " x " {
				t.Fatal("unsafe fields")
			}
		}
	}
}

func TestLimits(t *testing.T) {
	bomb := "a0: &a0 [x, x, x, x, x, x, x, x, x, x]\n"
	for i := range 9 {
		bomb += fmt.Sprintf("a%d: &a%d [%s*a%d]\n", i+1, i+1, strings.Repeat(fmt.Sprintf("*a%d, ", i), 9), i)
	}
	if s := readSub(t, bomb+"proxies: [{type: *a9}]"); len(s.Nodes) != 0 || s.Skipped != 1 {
		t.Error("alias bomb")
	}
	for _, s := range []string{
		strings.Repeat(" ", maxBody+1),
		strings.Repeat("bad://\n", maxNodes+1),
		"proxies: " + strings.Repeat("[", 100) + strings.Repeat("]", 100),
		`{"servers":` + strings.Repeat("[", 100) + strings.Repeat("]", 100) + "}",
		"proxy-providers: {x: {url: 'https://example.com/a'}}",
	} {
		if _, err := Read(s); err == nil {
			t.Error("accepted oversized or invalid document")
		}
	}
}

func FuzzRead(f *testing.F) {
	for _, s := range []string{"vmess://x", "ss://bad", "proxies: [{}]", `{"servers":[null]}`, "tuic://pw@example.com:123"} {
		f.Add(s)
	}
	f.Fuzz(func(t *testing.T, s string) {
		raw, err := Read(s)
		if err == nil && !json.Valid([]byte(raw)) {
			t.Fatal("invalid result")
		}
	})
}

func TestFieldPreservation(t *testing.T) {
	link := "vless://" + uuid + "@example.com:443?type=xhttp&mode=stream-up&security=tls&extra="
	extra := `{"downloadSettings":{"address":"example.com","port":8443,"network":"xhttp","security":"tls","tlsSettings":{"serverName":"example.com"},"xhttpSettings":{"path":"/down"}}}`
	opts := obj(readOne(t, link+url.QueryEscape(extra)).fields()["xhttp-opts"])
	if opts["mode"] != "stream-up" || obj(obj(opts["extra"])["downloadSettings"])["port"] != float64(8443) {
		t.Fatal("XHTTP download settings")
	}
	for _, bad := range []string{
		strings.Replace(extra, `"serverName"`, `"masterKeyLog"`, 1),
		strings.Replace(extra, `"serverName":"example.com"`, `"certificates":[{"certificateFile":"x"}]`, 1),
		`{"xmux":{"maxConcurrency":"4-9999999"}}`, `{"xPaddingBytes":"2147483648"}`,
	} {
		if readSub(t, link+url.QueryEscape(bad)).Skipped != 1 {
			t.Error("unsafe extra")
		}
	}
	n := readOne(t, `proxies:
 - {name: yes, type: anytls, server: example.com, port: 443, password: 00123}`)
	if n.Name != "yes" || n.fields()["password"] != "00123" {
		t.Fatal("plain YAML scalar")
	}
	s := readSub(t, `proxies:
 - {type: ss, plugin: obfs, plugin-opts: {mode: z}, server: example.com, port: 80, cipher: aes-128-gcm, password: pw}
 - {type: ss, plugin: v2ray-plugin, plugin-opts: {mode: websocket, private-key: file}, server: example.com, port: 80, cipher: aes-128-gcm, password: pw}
 - {type: anytls, server: example.com, port: 443, password: [bad]}
 - {type: socks5, server: example.com, port: 1080}
 - 1`)
	if len(s.Nodes) != 1 || s.Skipped != 4 {
		t.Fatal("isolation")
	}
	same := readOne(t, "socks://example.com:1080#  x  ")
	if same.Name != "  x  " || same.ID != s.Nodes[0].ID {
		t.Fatal("stable id")
	}
}

func TestNodeCount(t *testing.T) {
	body := strings.Repeat("bad://x\n", maxNodes-1) + "socks://example.com:1"
	s := readSub(t, body)
	if len(s.Nodes) != 1 || s.Skipped != maxNodes-1 {
		t.Fatal("boundary")
	}
	if _, err := Read(body + "\nbad://x"); err != tooLarge {
		t.Fatal("limit")
	}
}
