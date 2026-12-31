package kernel

import (
	"encoding/json"
	"maps"
	"net"
	"net/url"
	"strconv"
	"strings"

	"github.com/xtls/xray-core/core/configpb"
	"github.com/xtls/xray-core/infra/conf"
)

func validStream(p fields) bool {
	if p["network"] == nil || p["network"] == "raw" {
		p["network"] = "tcp"
	}
	network := str(p["network"])
	if network == "httpupgrade" {
		network = "ws"
		p["network"] = network
		if p["ws-opts"] == nil {
			p["ws-opts"] = fields{}
		}
		obj(p["ws-opts"])["v2ray-http-upgrade"] = true
	}
	if !oneOf(network, "ws grpc xhttp tcp http h2") {
		return false
	}
	if p["packet-encoding"] != nil && !oneOf(str(p["packet-encoding"]), "none xudp packet packetaddr") {
		return false
	}
	if p["packet-encoding"] != nil && (p["xudp"] != nil || p["packet-addr"] != nil) || p["xudp"] == true && p["packet-addr"] == true {
		return false
	}
	if p["type"] == "vless" && p["udp"] == true && (p["packet-encoding"] == "none" || p["xudp"] == false && p["packet-addr"] != true) {
		return false
	}
	for _, k := range []string{"ws", "grpc", "xhttp", "http", "h2"} {
		if v, ok := p[k+"-opts"]; ok && network != k {
			delete(p, k+"-opts")
		} else if ok && obj(v) == nil {
			return false
		}
	}
	o := obj(p[network+"-opts"])
	switch network {
	case "grpc":
		keep(o, "grpc-service-name grpc-user-agent mode authority")
		return stringFields(o, "grpc-service-name grpc-user-agent mode authority") && (o["mode"] == nil || oneOf(str(o["mode"]), "gun multi"))
	case "ws":
		keep(o, "headers path max-early-data early-data-header-name v2ray-http-upgrade v2ray-http-upgrade-fast-open")
		if !stringFields(o, "path early-data-header-name") || !headersOK(o["headers"]) ||
			!flags(o, "v2ray-http-upgrade v2ray-http-upgrade-fast-open") || !number(o, "max-early-data", 0, 8192) {
			return false
		}
		u, err := url.Parse(str(o["path"]))
		if err != nil {
			return false
		}
		if ed := u.Query().Get("ed"); ed != "" {
			if n := integer(ed); n < 0 || n > 8192 || o["max-early-data"] != nil {
				return false
			}
		}
	case "xhttp":
		return validXHTTP(o, true)
	case "http":
		return only(o, "method path headers")
	case "h2":
		return only(o, "host path")
	}
	return true
}

var xhttpKeys = map[string]string{
	"no-grpc-header":           "noGRPCHeader",
	"x-padding-bytes":          "xPaddingBytes",
	"x-padding-obfs-mode":      "xPaddingObfsMode",
	"x-padding-key":            "xPaddingKey",
	"x-padding-header":         "xPaddingHeader",
	"x-padding-placement":      "xPaddingPlacement",
	"x-padding-method":         "xPaddingMethod",
	"uplink-http-method":       "uplinkHTTPMethod",
	"session-placement":        "sessionIDPlacement",
	"session-key":              "sessionIDKey",
	"session-table":            "sessionIDTable",
	"session-length":           "sessionIDLength",
	"seq-placement":            "seqPlacement",
	"seq-key":                  "seqKey",
	"uplink-data-placement":    "uplinkDataPlacement",
	"uplink-data-key":          "uplinkDataKey",
	"uplink-chunk-size":        "uplinkChunkSize",
	"sc-max-each-post-bytes":   "scMaxEachPostBytes",
	"sc-min-posts-interval-ms": "scMinPostsIntervalMs",
}

var reuseKeys = map[string]string{
	"max-concurrency": "maxConcurrency", "max-connections": "maxConnections",
	"c-max-reuse-times": "cMaxReuseTimes", "h-max-request-times": "hMaxRequestTimes",
	"h-max-reusable-secs": "hMaxReusableSecs", "h-keep-alive-period": "hKeepAlivePeriod",
}

func validDownload(d fields) bool {
	if d == nil || !only(d, "address port network security tlsSettings realitySettings xhttpSettings") || d["network"] != "xhttp" {
		return false
	}
	if d["address"] != nil && !validServer(str(d["address"])) || !number(d, "port", 1, 65535) {
		return false
	}
	tls, reality := obj(d["tlsSettings"]), obj(d["realitySettings"])
	if !only(tls, "serverName fingerprint alpn pinnedPeerCertSha256 verifyPeerCertByName") || !only(reality, "serverName fingerprint publicKey shortId spiderX mldsa65Verify") {
		return false
	}
	if d["tlsSettings"] != nil && (tls == nil || d["security"] != "tls" || strings.EqualFold(str(tls["fingerprint"]), "unsafe")) {
		return false
	}
	if d["realitySettings"] != nil && (reality == nil || d["security"] != "reality" || !validSpider(str(reality["spiderX"]))) {
		return false
	}
	return d["xhttpSettings"] == nil || obj(d["xhttpSettings"]) != nil && validXHTTP(obj(d["xhttpSettings"]), false)
}

func validXHTTP(o fields, allowDownload bool) bool {
	if !stringFields(o, "host path mode") || o["mode"] != nil && !oneOf(str(o["mode"]), "auto packet-up stream-up stream-one") {
		return false
	}
	if o["reuse-settings"] != nil {
		reuse := obj(o["reuse-settings"])
		if reuse == nil || o["xmux"] != nil {
			return false
		}
		mux := fields{}
		for k, v := range reuse {
			if reuseKeys[k] == "" {
				return false
			}
			mux[reuseKeys[k]] = v
		}
		o["xmux"] = mux
		delete(o, "reuse-settings")
	}
	extra := obj(o["extra"])
	if o["extra"] != nil && extra == nil {
		return false
	}
	for k, v := range o {
		if oneOf(k, "path host mode extra") {
			continue
		}
		if extra != nil {
			return false
		}
		if k == "headers" {
			continue
		}
		if dst := xhttpKeys[k]; dst != "" {
			if o[dst] != nil {
				return false
			}
			o[dst] = v
			delete(o, k)
		}
	}
	if extra == nil {
		extra = maps.Clone(o)
		delete(extra, "path")
		delete(extra, "host")
		delete(extra, "mode")
	}
	if !only(extra, "headers noGRPCHeader noSSEHeader xPaddingBytes xPaddingObfsMode xPaddingKey "+
		"xPaddingHeader xPaddingPlacement xPaddingMethod uplinkHTTPMethod sessionIDPlacement "+
		"sessionIDKey sessionIDTable sessionIDLength seqPlacement seqKey uplinkDataPlacement "+
		"uplinkDataKey uplinkChunkSize scMaxEachPostBytes scMinPostsIntervalMs "+
		"scMaxBufferedPosts scStreamUpServerSecs xmux downloadSettings") {
		return false
	}
	if !headersOK(extra["headers"]) {
		return false
	}
	if d := extra["downloadSettings"]; d != nil && (!allowDownload || !validDownload(obj(d))) {
		return false
	}
	mux := obj(extra["xmux"])
	if extra["xmux"] != nil && mux == nil {
		return false
	}
	if !only(mux, "maxConcurrency maxConnections cMaxReuseTimes hMaxRequestTimes hMaxReusableSecs hKeepAlivePeriod") {
		return false
	}
	for _, m := range []fields{extra, mux} {
		for k, v := range m {
			cap := 86400
			switch k {
			case "sessionIDLength", "scMaxBufferedPosts", "maxConnections", "maxConcurrency":
				cap = 128
			case "xPaddingBytes":
				cap = 16384
			case "scMaxEachPostBytes", "uplinkChunkSize":
				cap = 4 << 20
			case "scMinPostsIntervalMs", "scStreamUpServerSecs", "cMaxReuseTimes", "hMaxRequestTimes", "hMaxReusableSecs", "hKeepAlivePeriod":
			default:
				continue
			}
			for n := range strings.SplitSeq(str(v), "-") {
				if i := integer(n); i < 0 || i > cap {
					return false
				}
			}
		}
	}
	return true
}

// 仅当 extra 中的每个参数在 mihomo 都有对应字段时才允许回退。
func borrowedXHTTP(o fields) (fields, bool) {
	out := fields{}
	copyKeys(out, o, "host path mode")
	extra := obj(o["extra"])
	if extra == nil {
		extra = o
	}
	copyKeys(out, extra, "headers")
	for k, v := range extra {
		if oneOf(k, "host path mode headers") {
			continue
		}
		if k == "xmux" {
			reuse := fields{}
			for dst, src := range reuseKeys {
				if x := obj(v)[src]; x != nil {
					reuse[dst] = x
				}
			}
			out["reuse-settings"] = reuse
			continue
		}
		found := false
		for dst, src := range xhttpKeys {
			if k == src {
				out[dst] = v
				found = true
				break
			}
		}
		if !found {
			return nil, false
		}
	}
	return out, true
}

func buildOutbound(c fields) (*configpb.OutboundHandlerConfig, error) {
	b, err := json.Marshal(c)
	if err != nil {
		return nil, invalid
	}
	var v conf.OutboundDetourConfig
	if json.Unmarshal(b, &v) != nil {
		return nil, invalid
	}
	return v.Build()
}

func nativeConfig(p fields) (fields, bool) {
	typ := str(p["type"])
	switch typ {
	case "tuic", "anytls", "ssr":
		return nil, false
	case "hysteria2":
		// Xray 的 Salamander 在拨号时才检查密钥长度。
		if p["obfs"] != nil && len(str(p["obfs-password"])) < 4 {
			return nil, false
		}
	case "vmess":
		if p["alterId"] != 0 || oneOf(str(p["cipher"]), "zero none") || p["global-padding"] == false || p["packet-encoding"] == "none" || p["xudp"] == false {
			return nil, false
		}
	case "ss":
		if p["plugin"] != nil || p["udp-over-tcp"] == true || p["udp-over-tcp-version"] != nil {
			return nil, false
		}
	}
	if p["skip-cert-verify"] == true || p["packet-addr"] == true || oneOf(str(p["packet-encoding"]), "packet packetaddr") {
		return nil, false
	}
	stream := fields{}
	if p["tls"] == true || typ == "hysteria2" {
		tls := fields{}
		copyKeys(tls, p, "sni:serverName alpn client-fingerprint:fingerprint fingerprint:pinnedPeerCertSha256")
		if r := obj(p["reality-opts"]); r != nil {
			if r["support-x25519mlkem768"] != nil {
				return nil, false
			}
			if tls["fingerprint"] == nil {
				tls["fingerprint"] = "chrome"
			}
			copyKeys(tls, r, "public-key:publicKey short-id:shortId spider-x:spiderX mldsa65-verify:mldsa65Verify")
			stream["security"], stream["realitySettings"] = "reality", tls
		} else {
			stream["security"], stream["tlsSettings"] = "tls", tls
		}
	}
	if !nativeStream(p, stream) {
		return nil, false
	}
	s := fields{"address": p["server"], "port": p["port"]}
	switch typ {
	case "vmess", "vless":
		copyKeys(s, p, "uuid:id cipher:security flow encryption")
		if p["authenticated-length"] == true {
			s["experiments"] = "AuthenticatedLength"
		}
		if p["xudp"] == true || p["packet-encoding"] == "xudp" {
			s["multiplex"] = fields{"xudpMaxInnerConns": 8, "xudpProxyUDP443": "allow"}
		}
	case "trojan":
		s["password"] = p["password"]
	case "ss":
		typ = "shadowsocks"
		copyKeys(s, p, "password cipher:method")
	case "socks5", "http":
		if typ == "socks5" {
			typ = "socks"
		}
		copyKeys(s, p, "username:user password:pass headers")
	case "hysteria2":
		typ = "hysteria"
		s["version"] = 2
		stream["network"] = "hysteria"
		stream["hysteriaSettings"] = fields{"version": 2, "auth": p["password"]}
		stream["finalmask"] = hysteriaMask(p)
	case "wireguard":
		peer := fields{"endpoint": net.JoinHostPort(str(p["server"]), str(p["port"]))}
		copyKeys(peer, p, "public-key:publicKey pre-shared-key:preSharedKey persistent-keepalive:keepAlive allowed-ips:allowedIPs")
		var ips []string
		for _, k := range []string{"ip", "ipv6"} {
			if p[k] != nil {
				ips = append(ips, str(p[k]))
			}
		}
		s = fields{"secretKey": p["private-key"], "address": ips, "peers": []fields{peer}, "noKernelTun": true, "remoteDNS": []string{"1.1.1.1"}}
		copyKeys(s, p, "reserved mtu dns:remoteDNS")
	}
	return fields{"protocol": typ, "settings": s, "streamSettings": stream}, true
}

func nativeStream(p, stream fields) bool {
	network := str(p["network"])
	o := obj(p[network+"-opts"])
	stream["network"] = network
	switch network {
	case "", "tcp":
		delete(stream, "network")
	case "h2":
		return false
	case "http":
		stream["network"] = "tcp"
		stream["tcpSettings"] = fields{"header": fields{"type": "http", "request": o}}
	case "ws":
		h := maps.Clone(obj(o["headers"]))
		path := str(o["path"])
		key := "wsSettings"
		if o["v2ray-http-upgrade"] == true {
			key = "httpupgradeSettings"
			stream["network"] = "httpupgrade"
		}
		if o["v2ray-http-upgrade-fast-open"] == true {
			return false
		}
		if eh := str(o["early-data-header-name"]); eh != "" && !strings.EqualFold(eh, "Sec-WebSocket-Protocol") {
			return false
		}
		if ed := integer(o["max-early-data"]); ed > 0 {
			u, _ := url.Parse(path)
			q := u.Query()
			q.Set("ed", strconv.Itoa(ed))
			u.RawQuery = q.Encode()
			path = u.String()
		}
		w := fields{"path": path, "headers": h}
		for k, v := range h {
			if strings.EqualFold(k, "Host") {
				w["host"] = v
				delete(h, k)
			}
		}
		stream[key] = w
	case "grpc":
		g := fields{"multiMode": o["mode"] == "multi"}
		copyKeys(g, o, "grpc-service-name:serviceName authority grpc-user-agent:user_agent")
		stream["grpcSettings"] = g
	case "xhttp":
		stream["xhttpSettings"] = o
	}
	return true
}

func hysteriaMask(p fields) fields {
	var masks []fields
	if p["ports"] != nil {
		hop := fields{"mode": "intervalRemote", "remotePorts": p["ports"]}
		copyKeys(hop, p, "hop-interval:interval")
		masks = append(masks, fields{"type": "udphop", "settings": hop})
	}
	if p["obfs"] != nil {
		s := fields{"password": p["obfs-password"]}
		if p["obfs"] == "gecko" {
			lo, hi := str(p["obfs-min-packet-size"]), str(p["obfs-max-packet-size"])

			s["packetSize"] = lo + "-" + hi
		}
		masks = append(masks, fields{"type": "salamander", "settings": s})
	}
	quic := fields{}
	for _, k := range []string{"up", "down"} {
		if b := str(p[k]); b != "" {
			quic["brutal"+strings.ToUpper(k[:1])+k[1:]] = b
			quic["congestion"] = "brutal"
		}
	}
	if strconv.IntSize == 32 {
		quic["initStreamReceiveWindow"], quic["maxStreamReceiveWindow"] = 256<<10, 4<<20
		quic["initConnectionReceiveWindow"], quic["maxConnectionReceiveWindow"] = 1<<20, 8<<20
	}
	return fields{"udp": masks, "quicParams": quic}
}
