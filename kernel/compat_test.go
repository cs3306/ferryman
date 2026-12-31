package kernel

import (
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
)

const testKey = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA"
const testID = "00000000-0000-4000-8000-000000000001"

func read(t *testing.T, body string) (names []string, skipped int) {
	t.Helper()
	s, err := Read(body)
	if err != nil {
		t.Fatalf("%v\n%s", err, body)
	}
	var v subscription
	if err := json.Unmarshal([]byte(s), &v); err != nil {
		t.Fatal(err)
	}
	for _, n := range v.Nodes {
		names = append(names, n.Name)
	}
	return names, v.Skipped
}

// 各家面板和转换器常见的写法：多余的参数、空字段、客户端自己的偏好，都不该让节点消失。
func TestRealWorldExtras(t *testing.T) {
	vmess := func(s string) string { return "vmess://" + base64.StdEncoding.EncodeToString([]byte(s)) }
	links := []string{
		"vless://" + testID + "@a.example.com:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.example.com&fp=chrome&pbk=" + testKey + "&sid=6ba85179e30d4fc2&spx=%2F&type=tcp&headerType=none&allowInsecure=0&alpn=h2#1",
		"vless://" + testID + "@a.example.com:443?encryption=none&security=tls&sni=a.example.com&type=ws&host=a.example.com&path=%2Fws%3Fed%3D2560&udp=1&tfo=1&group=x#2",
		"vless://" + testID + "@a.example.com:80?encryption=none&security=none&sni=a.example.com&type=ws&path=%2F&allowInsecure=1#3",
		vmess(`{"v":"2","ps":"4","add":"a.example.com","port":"443","id":"` + testID + `","aid":"0","scy":"auto","net":"ws","type":"none","host":"a.example.com","path":"/","tls":"tls","sni":"","alpn":"","fp":"","verify_cert":true,"class":1,"remark":"x"}`),
		vmess(`{"v":2,"ps":"5","add":"203.0.113.5","port":80,"id":"` + testID + `","aid":64,"net":"tcp","type":"none","host":"","path":"/","tls":"","sni":"b.example.com"}`),
		vmess(`{"v":"2","ps":"6","add":"203.0.113.5","port":"80","id":"` + testID + `","aid":"0","net":"ws","type":"none","host":"b.example.com","path":"/x","tls":"none","skip-cert-verify":false}`),
		"trojan://secret@a.example.com:443?security=tls&sni=a.example.com&type=tcp&headerType=none&allowInsecure=1&peer=a.example.com&group=x#7",
		"trojan://secret@a.example.com:443#8",
		"hysteria2://secret@a.example.com:443/?insecure=1&sni=a.example.com&obfs=none&mport=20000-30000&security=tls&alpn=h3&fastopen=0#9",
		"hysteria2://secret@a.example.com:443?insecure=0&sni=a.example.com&hopInterval=15-30#10",
		"tuic://" + testID + ":secret@a.example.com:443?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=a.example.com&allow_insecure=1&version=5&security=tls#11",
		"anytls://secret@a.example.com:443/?insecure=1&sni=a.example.com&type=tcp&security=tls&fp=chrome&idle=1#12",
		"ss://" + base64.RawURLEncoding.EncodeToString([]byte("aes-128-gcm:secret")) + "@203.0.113.5:8388/?group=x&tfo=0#13",
		"ss://" + base64.StdEncoding.EncodeToString([]byte("chacha20-ietf-poly1305:secret@203.0.113.5:8388")) + "#14",
	}
	links = append(links, "vless://my-own-id@a.example.com:443?security=tls#15")
	names, skipped := read(t, strings.Join(links, "\n"))
	if len(names) != len(links) || skipped != 0 {
		t.Fatalf("%v skipped=%d", names, skipped)
	}

	clash := `
port: 7890
dns: {enable: true}
proxies:
  - &base {name: A, type: ss, server: 203.0.113.5, port: 8388, cipher: aes-128-gcm, password: 123456, udp: true, tfo: true, mptcp: true, ip-version: ipv4, smux: {enabled: false}}
  - {<<: *base, name: B, port: 8389}
  - {name: C, type: vmess, server: a.example.com, port: 80, uuid: ` + testID + `, alterId: 0, cipher: auto, udp: true, tls: false, skip-cert-verify: true, servername: "", network: ws, ws-opts: {path: /, headers: {Host: a.example.com}}, ws-path: /, ws-headers: {Host: a.example.com}}
  - {name: D, type: vless, server: a.example.com, port: 443, uuid: ` + testID + `, tls: true, flow: xtls-rprx-vision, servername: www.example.com, client-fingerprint: chrome, skip-cert-verify: true, network: tcp, reality-opts: {public-key: ` + testKey + `, short-id: 01}, tfo: false, packet-encoding: xudp}
  - {name: E, type: trojan, server: a.example.com, port: 443, password: secret, sni: "", udp: true, network: tcp, ws-opts: {path: /}, alpn: [h2, http/1.1], fingerprint: chrome, country: XX}
  - {name: F, type: hysteria2, server: a.example.com, port: 443, ports: 20000-30000, password: secret, up: 100, down: 200 Mbps, sni: a.example.com, skip-cert-verify: false, obfs: "", hop-interval: 30, tfo: true}
  - {name: G, type: tuic, server: a.example.com, port: 443, uuid: ` + testID + `, password: secret, alpn: [h3], disable-sni: false, reduce-rtt: true, request-timeout: 8000, udp-relay-mode: native, congestion-controller: bbr, skip-cert-verify: true, version: 5}
  - {name: H, type: vless, server: a.example.com, port: 443, uuid: ` + testID + `, tls: true, network: grpc, servername: a.example.com, sni: a.example.com, grpc-opts: {grpc-service-name: x, ping-interval: 0}, client-fingerprint: "", ech-opts: {enable: false}}
proxy-groups:
  - {name: P, type: select, proxies: [A, B]}
rules: ["MATCH,P"]
`
	if names, skipped := read(t, clash); strings.Join(names, "") != "ABCDEFGH" || skipped != 0 {
		t.Fatalf("%v skipped=%d", names, skipped)
	}

	sing := `{"outbounds":[
{"type":"selector","tag":"P","outbounds":["A"]},
{"type":"vless","tag":"A","server":"a.example.com","server_port":443,"uuid":"` + testID + `","flow":"xtls-rprx-vision","domain_strategy":"ipv4_only","tcp_fast_open":true,"multiplex":{"enabled":false},"tls":{"enabled":true,"server_name":"www.example.com","min_version":"1.2","utls":{"enabled":true,"fingerprint":"chrome"},"reality":{"enabled":true,"public_key":"` + testKey + `","short_id":"01"}}},
{"type":"hysteria2","tag":"B","server":"a.example.com","server_port":443,"password":"secret","tls":{"enabled":true,"server_name":"a.example.com","alpn":["h3"]},"domain_resolver":"local"},
{"type":"vmess","tag":"C","server":"a.example.com","server_port":80,"uuid":"` + testID + `","security":"auto","alter_id":0,"tls":{"enabled":false,"insecure":true},"transport":{"type":"ws","path":"/","headers":{"Host":"a.example.com"},"max_early_data":0}},
{"type":"direct","tag":"direct"}]}`
	if names, skipped := read(t, sing); strings.Join(names, "") != "ABC" || skipped != 0 {
		t.Fatalf("%v skipped=%d", names, skipped)
	}
}

// 认不出又绕不过去的，要老实算进「不支持」。
func TestCriticalOptionsAreSkipped(t *testing.T) {
	links := []string{
		"vless://" + testID + "@a.example.com:443?security=tls&type=kcp&seed=x#1",
		"vless://" + testID + "@a.example.com:443?security=xtls&type=tcp#2",
		"vless://" + testID + "@a.example.com:443?security=tls&type=tcp&ech=abcd#3",
		"anytls://secret@a.example.com:443?security=reality&pbk=" + testKey + "#4",
		"ss://" + base64.RawURLEncoding.EncodeToString([]byte("aes-128-gcm:secret")) + "@203.0.113.5:8388?type=ws&security=tls#5",
		"snell://x@a.example.com:443#6",
	}
	if names, skipped := read(t, strings.Join(links, "\n")); len(names) != 0 || skipped != len(links) {
		t.Fatalf("%v skipped=%d", names, skipped)
	}
	clash := `proxies:
  - {name: A, type: trojan, server: a.example.com, port: 443, password: secret, ech-opts: {enable: true}}
  - {name: B, type: anytls, server: a.example.com, port: 443, password: secret, reality-opts: {public-key: ` + testKey + `}}
  - {name: C, type: wireguard, server: a.example.com, port: 443, ip: 10.0.0.2, private-key: AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=, public-key: AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=, amnezia-wg-option: {jc: 1}}
`
	if names, skipped := read(t, clash); len(names) != 0 || skipped != 3 {
		t.Fatalf("%v skipped=%d", names, skipped)
	}
}
