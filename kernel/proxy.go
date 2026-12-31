package kernel

import (
	"encoding/base64"
	"encoding/hex"
	"maps"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"unicode"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/convert"
	mtls "github.com/metacubex/mihomo/component/tls"
	C "github.com/metacubex/mihomo/constant"
	xid "github.com/xtls/xray-core/common/uuid"
	"github.com/xtls/xray-core/core/configpb"
	"github.com/xtls/xray-core/infra/conf"
	ss2022 "github.com/xtls/xray-core/proxy/shadowsocks_2022"
	"golang.org/x/net/http/httpguts"
)

type exit struct {
	native   *configpb.OutboundHandlerConfig
	borrowed C.Proxy
	reality  fields
}

const tlsKeys = " sni alpn client-fingerprint fingerprint skip-cert-verify"
const streamKeys = tlsKeys + " network tls ws-opts grpc-opts xhttp-opts http-opts h2-opts reality-opts"

// 这些写了却不支持，硬连必然失败或者少一层保护。
const critical = "reality-opts plugin obfs encryption flow restls-opts jls-opts shadow-tls-opts kcp-opts quic-opts amnezia-wg-option certificate private-key"

var optionsByType = map[string]string{
	"vless":  "uuid flow encryption packet-encoding xudp packet-addr" + streamKeys,
	"vmess":  "uuid cipher alterId packet-encoding xudp packet-addr global-padding authenticated-length" + streamKeys,
	"trojan": "password" + streamKeys,
	"ss":     "password cipher plugin plugin-opts udp-over-tcp udp-over-tcp-version",
	"ssr":    "password cipher protocol protocol-param obfs obfs-param",
	"tuic": "uuid password token congestion-controller udp-relay-mode disable-sni reduce-rtt " +
		"udp-over-stream udp-over-stream-version heartbeat-interval request-timeout fast-open " +
		"max-open-streams max-udp-relay-packet-size ip sni alpn fingerprint skip-cert-verify",
	"anytls":    "password idle-session-check-interval idle-session-timeout min-idle-session disable-reuse" + tlsKeys,
	"hysteria2": "password ports hop-interval up down obfs obfs-password obfs-min-packet-size obfs-max-packet-size sni alpn fingerprint skip-cert-verify",
	"wireguard": "ip ipv6 private-key public-key pre-shared-key mtu reserved allowed-ips persistent-keepalive dns",
	"http":      "username password headers tls" + tlsKeys,
	"socks5":    "username password tls" + tlsKeys,
}

func validServer(host string) bool {
	if host == "" || len(host) > 253 || strings.IndexFunc(host, func(r rune) bool { return unicode.IsControl(r) || unicode.IsSpace(r) }) >= 0 {
		return false
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		return ip.Zone() == ""
	}
	if strings.ContainsAny(host, "/:@#?%[]\\") {
		return false
	}
	for _, r := range host {
		if !unicode.IsLetter(r) && !unicode.IsDigit(r) && !strings.ContainsRune("-_.", r) {
			return false
		}
	}
	for label := range strings.SplitSeq(strings.TrimSuffix(host, "."), ".") {
		if len(label) == 0 || len(label) > 63 || label[0] == '-' || strings.HasSuffix(label, "-") {
			return false
		}
	}
	return true
}
func uuidOK(s string) bool {
	if len(s) == 36 && s[8] == '-' && s[13] == '-' && s[18] == '-' && s[23] == '-' {
		s = strings.ReplaceAll(s, "-", "")
	}
	b, err := hex.DecodeString(s)
	return len(b) == 16 && err == nil
}
func flags(p fields, keys string) bool {
	for key := range strings.FieldsSeq(keys) {
		if v, ok := p[key]; ok {
			b, ok := boolean(v)
			if !ok {
				return false
			}
			p[key] = b
		}
	}
	return true
}
func number(p fields, k string, lo, hi int) bool {
	v, ok := p[k]
	if !ok {
		return true
	}
	n := integer(v)
	if n < lo || n > hi {
		return false
	}
	p[k] = n
	return true
}
func stringFields(p fields, keys string) bool {
	for k := range strings.FieldsSeq(keys) {
		if v, ok := p[k]; ok {
			if _, ok := v.(string); !ok {
				return false
			}
		}
	}
	return true
}

func headersOK(v any) bool {
	if v == nil {
		return true
	}
	if obj(v) == nil {
		return false
	}
	for k, x := range obj(v) {
		s, ok := x.(string)
		if !ok || !httpguts.ValidHeaderFieldName(k) || !httpguts.ValidHeaderFieldValue(s) {
			return false
		}
	}
	return true
}

// Reality 会用这些参数控制失败后的请求次数和内存分配。
func validSpider(path string) bool {
	if path == "" {
		return true
	}
	u, err := url.Parse(path)
	if err != nil || !strings.HasPrefix(path, "/") || u.Host != "" {
		return false
	}
	q, err := url.ParseQuery(u.RawQuery)
	if err != nil {
		return false
	}
	for k, limit := range map[string]int{"p": 16384, "c": 8, "t": 8, "i": 10000, "r": 10000} {
		if !q.Has(k) {
			continue
		}
		a, b, pair := strings.Cut(q.Get(k), "-")
		if !pair {
			b = a
		}
		if len(q[k]) != 1 || integer(a) < 0 || integer(b) < integer(a) || integer(b) > limit {
			return false
		}
	}
	return true
}

func validate(p fields) bool {
	typ := strings.ToLower(str(p["type"]))
	p["type"] = typ
	if protocols[typ] == "" {
		return false
	}
	for _, k := range []string{"dialer-proxy", "routing-mark", "interface-name"} {
		delete(p, k)
	}
	if str(p["servername"]) != "" {
		p["sni"] = p["servername"]
	}
	for k, v := range p {
		if oneOf(k, critical) && !oneOf(k, optionsByType[typ]) && v != nil && v != "" && v != false {
			return false
		}
	}
	if ech := obj(p["ech-opts"]); ech["enable"] == true {
		return false
	}
	keep(p, "name type server port udp "+optionsByType[typ])
	if p["reality-opts"] != nil {
		p["client-fingerprint"] = "chrome"
		// REALITY 自己验身份，这几项对它没有意义。
		for _, k := range []string{"skip-cert-verify", "alpn", "fingerprint"} {
			delete(p, k)
		}
	}
	if !stringFields(p, "server sni fingerprint client-fingerprint username flow encryption uuid token cipher "+
		"plugin network obfs obfs-password obfs-param protocol protocol-param") || !headersOK(p["headers"]) {
		return false
	}
	if strings.EqualFold(str(p["client-fingerprint"]), "unsafe") || p["sni"] != nil && !validServer(str(p["sni"])) {
		return false
	}
	if !validServer(str(p["server"])) || !flags(p, "udp tls skip-cert-verify disable-sni reduce-rtt fast-open udp-over-stream "+
		"udp-over-tcp disable-reuse xudp packet-addr global-padding authenticated-length") {
		return false
	}
	if typ == "hysteria2" && !hysteriaOptions(p) {
		return false
	}
	if p["port"] == nil || !number(p, "port", 1, 65535) {
		return false
	}
	if typ == "http" && p["udp"] == true {
		return false
	}
	if p["udp"] == nil {
		p["udp"] = typ != "http"
	}
	if p["tls"] == nil && oneOf(typ, "vless vmess http socks5") && p["reality-opts"] == nil {
		p["tls"] = false
	}
	if p["password"] != nil {
		if str(p["password"]) == "" && p["password"] != "" {
			return false
		}
		p["password"] = str(p["password"])
	}
	if typ == "vless" || typ == "vmess" || typ == "tuic" && p["token"] == nil {
		if id := str(p["uuid"]); typ != "tuic" && len(id) > 0 && len(id) <= 30 {
			// 自己起的短 id，按 Xray 的规则换算
			u, _ := xid.ParseString(id)
			p["uuid"] = u.String()
		} else if !uuidOK(id) {
			return false
		}
	}
	if oneOf(typ, "ss ssr trojan hysteria2 anytls tuic") && str(p["password"]) == "" && str(p["token"]) == "" {
		return false
	}
	if oneOf(typ, "trojan hysteria2 anytls tuic") && len(str(p["password"])) > 4096 {
		return false
	}
	if typ == "trojan" && p["tls"] == nil {
		p["tls"] = true
	}
	if p["reality-opts"] != nil {
		r := obj(p["reality-opts"])
		key, err := base64.RawURLEncoding.DecodeString(str(r["public-key"]))
		if err != nil || len(key) != 32 || !stringFields(r, "public-key short-id spider-x mldsa65-verify") || !flags(r, "support-x25519mlkem768") {
			return false
		}
		if sid, err := hex.DecodeString(str(r["short-id"])); err != nil || len(sid) > 8 {
			return false
		}
		keep(r, "public-key short-id spider-x mldsa65-verify support-x25519mlkem768")
		if !validSpider(str(r["spider-x"])) {
			delete(r, "spider-x")
		}
		if p["tls"] == false {
			return false
		}
		p["tls"] = true
	}
	if oneOf(typ, "vless vmess trojan socks5 http") && p["tls"] != true {
		for k := range strings.FieldsSeq(tlsKeys) {
			delete(p, k)
		}
	}
	if pin := str(p["fingerprint"]); pin != "" {
		pin = strings.ReplaceAll(pin, ":", "")
		b, err := hex.DecodeString(pin)
		if err == nil && len(b) == 32 {
			p["fingerprint"] = strings.ToLower(pin)
		} else if p["skip-cert-verify"] == true {
			return false
		} else {
			// 有人把 client-fingerprint 错写在这里，证书仍按正常办法验
			delete(p, "fingerprint")
		}
	}
	if p["alpn"] != nil {
		a := list(p["alpn"])
		if len(a) == 0 {
			return false
		}
		for _, v := range a {
			if s, ok := v.(string); !ok || s == "" || len(s) > 255 {
				return false
			}
		}
	}
	if oneOf(typ, "vless vmess trojan") && !validStream(p) {
		return false
	}
	switch typ {
	case "vless":
		if p["encryption"] == nil {
			p["encryption"] = "none"
		}
		if flow := str(p["flow"]); flow != "" && (!oneOf(flow, "xtls-rprx-vision xtls-rprx-vision-udp443") || p["tls"] != true || p["network"] != "tcp") {
			return false
		}
	case "vmess":
		if p["cipher"] == nil {
			p["cipher"] = "auto"
		}
		if !oneOf(str(p["cipher"]), "auto aes-128-gcm chacha20-poly1305 none zero") || !number(p, "alterId", 0, 1024) {
			return false
		}
		if p["alterId"] == nil {
			p["alterId"] = 0
		}
	case "ss":
		if !number(p, "udp-over-tcp-version", 1, 2) || p["udp-over-tcp-version"] != nil && p["udp-over-tcp"] != true {
			return false
		}
		method, password := str(p["cipher"]), str(p["password"])
		if strings.HasPrefix(method, "2022-") {
			m, err := ss2022.GetCipherMethod(method)
			if err != nil {
				return false
			}
			keys, err := ss2022.ParsePSKList(password, m.KeySaltLength)
			if err != nil || len(keys) == 0 || m.IsChaCha && len(keys) > 1 {
				return false
			}
		}
		if p["plugin"] == "" {
			delete(p, "plugin")
		}
		if p["plugin"] != nil || p["plugin-opts"] != nil {
			o := obj(p["plugin-opts"])
			if o == nil || !headersOK(o["headers"]) || !stringFields(o, "host path mode password fingerprint") {
				return false
			}
			switch p["plugin"] {
			case "obfs":
				if !only(o, "mode host") || !oneOf(str(o["mode"]), "http tls") {
					return false
				}
			case "v2ray-plugin", "gost-plugin":
				opts := "tls mux skip-cert-verify"
				if p["plugin"] == "v2ray-plugin" {
					opts += " v2ray-http-upgrade v2ray-http-upgrade-fast-open"
				}
				if !only(o, "mode host path headers fingerprint "+opts) || !flags(o, opts) || o["tls"] != true && (o["skip-cert-verify"] == true || o["fingerprint"] != nil) {
					return false
				}
			case "shadow-tls":
				if !only(o, "password host fingerprint skip-cert-verify version alpn") || !flags(o, "skip-cert-verify") || !number(o, "version", 1, 3) {
					return false
				}
			default:
				return false
			}
		}
	case "ssr":
		return str(p["cipher"]) != "" && str(p["protocol"]) != "" && str(p["obfs"]) != ""
	case "anytls":
		return number(p, "min-idle-session", 0, 8) && number(p, "idle-session-check-interval", 1, 86400) && number(p, "idle-session-timeout", 1, 86400)
	case "tuic":
		if p["token"] != nil && (str(p["token"]) == "" || p["uuid"] != nil || p["password"] != nil) {
			return false
		}
		if p["disable-sni"] == true && p["skip-cert-verify"] != true && p["fingerprint"] == nil {
			return false
		}
		if p["udp-relay-mode"] != nil && !oneOf(str(p["udp-relay-mode"]), "native quic") {
			return false
		}
		if p["congestion-controller"] != nil && !oneOf(str(p["congestion-controller"]), "bbr cubic new_reno new-reno") {
			return false
		}
		if p["ip"] != nil {
			if ip, err := netip.ParseAddr(str(p["ip"])); err != nil || ip.Zone() != "" {
				return false
			}
		}
		if p["congestion-controller"] == "new-reno" {
			p["congestion-controller"] = "new_reno"
		}
		if !number(p, "udp-over-stream-version", 1, 2) || p["udp-over-stream-version"] != nil && p["udp-over-stream"] != true {
			return false
		}
		return number(p, "max-udp-relay-packet-size", 512, 1350) && number(p, "max-open-streams", 2, 1024) && number(p, "heartbeat-interval", 100, 600000) && number(p, "request-timeout", 100, 60000)
	case "wireguard":
		return wireguardOptions(p)
	case "http", "socks5":
		return (str(p["username"]) == "") == (str(p["password"]) == "") && len(str(p["username"])) <= 255 && len(str(p["password"])) <= 255
	}
	return true
}

func wireguardOptions(p fields) bool {
	for _, k := range []string{"private-key", "public-key", "pre-shared-key"} {
		if k == "pre-shared-key" && p[k] == nil {
			continue
		}
		s, err := conf.ParseWireGuardKey(str(p[k]))
		if err != nil || len(s) != 64 {
			return false
		}
	}
	for _, k := range []string{"ip", "ipv6"} {
		if p[k] == nil {
			continue
		}
		s := str(p[k])
		a, err := netip.ParseAddr(s)
		if err != nil {
			prefix, e := netip.ParsePrefix(s)
			if e != nil {
				return false
			}
			a = prefix.Addr()
		}
		if a.Is4() != (k == "ip") {
			return false
		}
	}
	if p["reserved"] != nil {
		r := list(p["reserved"])
		if len(r) != 3 {
			return false
		}
		for _, x := range r {
			if n := integer(x); n < 0 || n > 255 {
				return false
			}
		}
	}
	if p["allowed-ips"] != nil {
		if len(list(p["allowed-ips"])) == 0 {
			return false
		}
		for _, s := range list(p["allowed-ips"]) {
			if _, e := netip.ParsePrefix(str(s)); e != nil {
				return false
			}
		}
	}
	return (p["ip"] != nil || p["ipv6"] != nil) && number(p, "mtu", 576, 9000) && number(p, "persistent-keepalive", 0, 65535)
}

func hysteriaOptions(p fields) bool {
	// 限速写错了就当没写，用默认的拥塞控制
	for _, k := range []string{"up", "down"} {
		if p[k] == nil {
			continue
		}
		speed := strings.TrimSpace(str(p[k]))
		delete(p, k)
		if len(speed) > 20 {
			continue
		}
		if _, err := strconv.Atoi(speed); err == nil {
			speed += " Mbps"
		}
		scale := uint64(8)
		if strings.HasSuffix(speed, "Bps") {
			scale = 64
		}
		if n, err := conf.Bandwidth(speed).Bps(); err == nil && n > 0 && n*scale <= 1<<40 {
			p[k] = strconv.FormatUint(n*scale, 10) + " bps"
		}
	}
	if p["obfs"] == "none" {
		delete(p, "obfs")
	}
	if p["hop-interval"] != nil && integer(p["hop-interval"]) < 5 {
		delete(p, "hop-interval")
	}
	if p["obfs"] != nil {
		if !oneOf(str(p["obfs"]), "salamander gecko") || str(p["obfs-password"]) == "" {
			return false
		}
	} else if str(p["obfs-password"]) != "" {
		return false
	}
	if (p["obfs-min-packet-size"] != nil || p["obfs-max-packet-size"] != nil) && p["obfs"] != "gecko" {
		return false
	}
	if p["obfs"] == "gecko" {
		if p["obfs-min-packet-size"] == nil {
			p["obfs-min-packet-size"] = 512
		}
		if p["obfs-max-packet-size"] == nil {
			p["obfs-max-packet-size"] = 1200
		}
	}
	if p["obfs"] == "gecko" && (!number(p, "obfs-min-packet-size", 1, 2048) || !number(p, "obfs-max-packet-size", 1, 2048) || integer(p["obfs-min-packet-size"]) > integer(p["obfs-max-packet-size"])) {
		return false
	}
	if p["ports"] == nil {
		delete(p, "hop-interval")
		return true
	}
	total := 0
	for part := range strings.SplitSeq(str(p["ports"]), ",") {
		first, last, ok := strings.Cut(part, "-")
		if !ok {
			last = first
		}
		a, b := integer(first), integer(last)
		if a < 1 || b < a || b > 65535 {
			return false
		}
		total += b - a + 1
		if total > 65535 {
			return false
		}
		if p["port"] == nil {
			p["port"] = a
		}
	}
	return number(p, "hop-interval", 5, 86400)
}

// native 为空时才构造 mihomo 出口，读取订阅时也验证实际构造参数。
func prepare(p fields) (out exit, err error) {
	defer protect(&err)
	if !validate(p) {
		return out, invalid
	}
	if p["reality-opts"] != nil {
		out.reality = p
	}
	if c, ok := nativeConfig(p); ok {
		out.native, err = buildOutbound(c)
		if err == nil {
			return out, nil
		}
		if !oneOf(str(p["type"]), "ss vless trojan") {
			return exit{}, invalid
		}
	}
	out.borrowed = borrow(borrowOptions(p, true))
	if out.borrowed == nil {
		return exit{}, invalid
	}
	return out, nil
}

func borrow(options fields) C.Proxy {
	defer func() { recover() }()
	if options == nil {
		return nil
	}
	p, err := adapter.ParseProxy(options, proxyOptions...)
	if err != nil {
		return nil
	}
	return p
}

func borrowOptions(p fields, mlkem bool) fields {
	if !canBorrow(p) {
		return nil
	}
	if p["type"] == "ss" && convert.VerifyMethod(str(p["cipher"]), str(p["password"])) != nil {
		return nil
	}
	if fp := str(p["client-fingerprint"]); fp != "" && fp != "none" {
		if _, ok := mtls.GetFingerprint(fp); !ok {
			return nil
		}
	}
	options := maps.Clone(p)
	if r := obj(p["reality-opts"]); r != nil {
		opts := fields{"support-x25519mlkem768": mlkem}
		copyKeys(opts, r, "public-key short-id")
		options["reality-opts"] = opts
	}
	options["name"] = "proxy"
	if strconv.IntSize == 32 {
		switch p["type"] {
		case "tuic":
			options["recv-window-conn"], options["recv-window"] = 4<<20, 8<<20
		case "hysteria2":
			options["initial-stream-receive-window"], options["max-stream-receive-window"] = 256<<10, 4<<20
			options["initial-connection-receive-window"], options["max-connection-receive-window"] = 1<<20, 8<<20
		}
	}
	if p["network"] == "xhttp" {
		opts, ok := borrowedXHTTP(obj(p["xhttp-opts"]))
		if !ok {
			return nil
		}
		options["xhttp-opts"] = opts
	}
	if oneOf(str(p["type"]), "vless vmess") && p["sni"] != nil {
		options["servername"] = p["sni"]
		delete(options, "sni")
	}
	return options
}

func canBorrow(p fields) bool {
	typ := str(p["type"])
	if typ == "wireguard" || typ == "trojan" && p["tls"] != true {
		return false
	}
	if oneOf(typ, "http socks5") && (p["alpn"] != nil || p["client-fingerprint"] != nil || typ == "socks5" && p["sni"] != nil) {
		return false
	}
	if p["network"] == "xhttp" && typ != "vless" || p["flow"] == "xtls-rprx-vision-udp443" || typ == "trojan" && oneOf(str(p["network"]), "http h2") {
		return false
	}
	// mihomo 的 ws 不走 REALITY，会把节点身份发给伪装网站。
	if r := obj(p["reality-opts"]); r != nil && (p["network"] == "ws" || !only(r, "public-key short-id spider-x support-x25519mlkem768")) {
		return false
	}
	if g := obj(p["grpc-opts"]); g != nil && (g["mode"] == "multi" || g["authority"] != nil) {
		return false
	}
	if p["network"] == "grpc" && p["tls"] != true {
		return false
	}
	return true
}
