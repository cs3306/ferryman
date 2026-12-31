package kernel

import (
	"encoding/json"
	"net/url"
	"strconv"
	"strings"
)

func boolean(v any) (bool, bool) {
	if b, ok := v.(bool); ok {
		return b, true
	}
	b, err := strconv.ParseBool(str(v))
	return b, err == nil
}

func linkProxy(line string) (fields, bool) {
	scheme, rest, _ := strings.Cut(line, "://")
	scheme = strings.ToLower(scheme)
	switch scheme {
	case "ssr":
		return ssrLink(rest), false
	case "vmess":
		if !strings.Contains(rest, "@") {
			return vmessJSON(rest), false
		}
	case "hy2":
		scheme = "hysteria2"
	case "socks", "socks5h":
		scheme = "socks5"
	case "wg":
		scheme = "wireguard"
	}
	if protocols[scheme] == "" && scheme != "https" {
		return nil, false
	}
	var ports string
	if scheme == "hysteria2" {
		// net/url 不接受端口范围。
		end := strings.IndexAny(rest, "/?#")
		if end < 0 {
			end = len(rest)
		}
		authority := rest[:end]
		i := strings.LastIndexByte(authority, ':')
		if i > strings.LastIndexAny(authority, "@]") && strings.ContainsAny(authority[i+1:], ",-") {
			ports = authority[i+1:]
			rest = authority[:i+1] + ports[:strings.IndexAny(ports, ",-")] + rest[end:]
		}
	}
	if scheme == "ss" {
		raw, tail, found := strings.Cut(rest, "#")
		addr, q, hasQuery := strings.Cut(raw, "?")
		if !strings.Contains(addr, "@") {
			decoded := decode64(strings.TrimSuffix(addr, "/"))
			idx := strings.LastIndexByte(decoded, '@')
			if idx < 0 {
				return nil, false
			}
			method, pass, ok := strings.Cut(decoded[:idx], ":")
			if !ok {
				return nil, false
			}
			rest = url.UserPassword(method, pass).String() + decoded[idx:]
			if hasQuery {
				rest += "?" + q
			}
			if found {
				rest += "#" + tail
			}
		}
	}
	if scheme == "wireguard" || scheme == "ss" || scheme == "socks5" {
		authority, _, _ := strings.Cut(rest, "#")
		authority, _, _ = strings.Cut(authority, "?")
		if i := strings.LastIndexByte(authority, '@'); i >= 0 {
			rest = strings.ReplaceAll(rest[:i], "/", "%2F") + rest[i:]
		}
	}
	u, err := url.Parse(scheme + "://" + rest)
	if err != nil {
		return nil, false
	}
	user := u.User.Username()
	pass, hasPass := u.User.Password()
	port := u.Port()
	if scheme == "http" || scheme == "https" {
		if !(user != "" && pass != "") && !(port != "" && u.Path == "" && u.RawQuery == "" && u.User == nil) {
			return nil, true
		}
		if port == "" {
			port = map[string]string{"http": "80", "https": "443"}[scheme]
		}
	} else if u.Path != "" && u.Path != "/" {
		return nil, false
	}
	if scheme == "hysteria2" && port == "" {
		port = "443"
	}
	if scheme == "ss" {
		u.RawQuery = strings.ReplaceAll(u.RawQuery, ";", "%3B")
	}
	q, err := url.ParseQuery(u.RawQuery)
	if err != nil {
		return nil, false
	}
	params := fields{}
	for k, a := range q {
		if a[0] != "" {
			params[k] = a[0]
		}
	}
	p := fields{"name": u.Fragment, "server": u.Hostname(), "port": port, "type": scheme}
	if scheme == "https" {
		p["type"] = "http"
		p["tls"] = true
	}
	switch scheme {
	case "ss":
		if !hasPass {
			user, pass, hasPass = strings.Cut(decode64(user), ":")
		}
		if !hasPass || params["type"] != nil && params["type"] != "tcp" || params["security"] != nil && params["security"] != "none" {
			return nil, false
		}
		p["cipher"], p["password"] = user, pass
		copyKeys(p, params, "uot:udp-over-tcp udp-over-tcp")
		if plugin := q.Get("plugin"); plugin != "" {
			pluginOptions(p, plugin)
		}
		return p, false
	case "wireguard":
		if hasPass {
			return nil, false
		}
		p["private-key"] = user
		copyKeys(p, params, "publickey:public-key publicKey:public-key public-key presharedkey:pre-shared-key "+
			"preSharedKey:pre-shared-key pre-shared-key mtu keepalive:persistent-keepalive ip ipv6")
		addresses(p, strings.Split(q.Get("address"), ","))
		if s := q.Get("reserved"); s != "" {
			var r []int
			for n := range strings.SplitSeq(s, ",") {
				r = append(r, integer(n))
			}
			p["reserved"] = r
		}
		for _, k := range []string{"public-key", "pre-shared-key"} {
			if v := str(p[k]); v != "" {
				p[k] = strings.ReplaceAll(v, " ", "+")
			}
		}
		return p, false
	case "socks5", "http", "https":
		if !hasPass && user != "" && scheme == "socks5" {
			user, pass, hasPass = strings.Cut(decode64(user), ":")
			if !hasPass {
				return nil, false
			}
		}
		if user != "" || hasPass {
			p["username"], p["password"] = user, pass
		}
	case "tuic":
		if hasPass {
			p["uuid"], p["password"] = user, pass
		} else {
			p["token"] = user
		}
		copyKeys(p, params, "congestion_control:congestion-controller congestion-controller "+
			"udp_relay_mode:udp-relay-mode udp-relay-mode disable_sni:disable-sni "+
			"reduce_rtt:reduce-rtt zero_rtt_handshake:reduce-rtt udp_over_stream:udp-over-stream")
	case "anytls":
		if hasPass {
			user = pass
		}
		p["password"] = user
	case "hysteria2", "trojan":
		if hasPass {
			user += ":" + pass
		}
		p["password"] = user
		if scheme == "hysteria2" {
			if ports != "" {
				p["ports"] = ports
			}
			copyKeys(p, params, "obfs obfs-password mport:ports ports hopInterval:hop-interval hop-interval up down")
		}
	case "vless", "vmess":
		if hasPass {
			return nil, false
		}
		p["uuid"] = user
		if scheme == "vmess" {
			copyKeys(p, params, "encryption:cipher aid:alterId alterId")
		}
		if scheme == "vless" {
			copyKeys(p, params, "flow encryption")
		}
	}
	if !linkOptions(p, params) {
		return nil, false
	}
	return p, false
}

func linkOptions(p, q fields) bool {
	typ := str(p["type"])
	if q["fm"] != nil || q["ech"] != nil {
		return false
	}
	switch typ {
	case "vless", "vmess", "trojan":
		sec := str(q["security"])
		if typ == "trojan" && sec == "" {
			sec = "tls"
		}
		switch sec {
		case "reality":
			r := fields{}
			copyKeys(r, q, "pbk:public-key sid:short-id spx:spider-x pqv:mldsa65-verify support-x25519mlkem768")
			p["reality-opts"] = r
			p["tls"] = true
		case "tls":
			p["tls"] = true
		case "none", "":
			p["tls"] = false
		default:
			return false
		}
		copyKeys(p, q, "packetEncoding:packet-encoding")
		if !transportLink(p, q) {
			return false
		}
	default:
		if q["security"] != nil && !oneOf(str(q["security"]), "tls none") {
			return false
		}
	}
	copyKeys(p, q, "sni peer:sni serverName:sni fp:client-fingerprint pcs:fingerprint "+
		"pinSHA256:fingerprint hpkp:fingerprint insecure:skip-cert-verify "+
		"allowInsecure:skip-cert-verify allow_insecure:skip-cert-verify skip-cert-verify")
	if a := str(q["alpn"]); a != "" {
		p["alpn"] = strings.Split(a, ",")
	}
	return true
}

func transportLink(p, q fields) bool {
	network := str(q["type"])
	if network == "" || network == "raw" {
		network = "tcp"
	}
	if network == "http" {
		network = "h2"
	}
	header := str(q["headerType"])
	if header != "" && header != "none" {
		if header != "http" || network != "tcp" {
			return false
		}
		network = "http"
	}
	p["network"] = network
	opt := fields{}
	switch network {
	case "tcp":
	case "ws", "httpupgrade":
		copyKeys(opt, q, "path ed:max-early-data eh:early-data-header-name")
		if q["host"] != nil {
			opt["headers"] = fields{"Host": q["host"]}
		}
		if network == "httpupgrade" {
			opt["v2ray-http-upgrade"] = true
			p["network"] = "ws"
		}
		p["ws-opts"] = opt
	case "http", "h2":
		copyKeys(opt, q, "method")
		if q["host"] != nil {
			hosts := strings.Split(str(q["host"]), ",")
			if network == "http" {
				opt["headers"] = fields{"Host": hosts}
			} else {
				opt["host"] = hosts
			}
		}
		if q["path"] != nil {
			opt["path"] = q["path"]
			if network == "http" {
				opt["path"] = strings.Split(str(q["path"]), ",")
			}
		}
		p[network+"-opts"] = opt
	case "grpc":
		copyKeys(opt, q, "path:grpc-service-name serviceName:grpc-service-name host:authority authority mode")
		p["grpc-opts"] = opt
	case "xhttp":
		copyKeys(opt, q, "host path mode")
		if q["extra"] != nil {
			var extra fields
			if !boundedJSON(str(q["extra"]), &extra) || extra == nil {
				return false
			}
			opt["extra"] = extra
		}
		p["xhttp-opts"] = opt
	default:
		return false
	}
	return true
}

func vmessJSON(raw string) fields {
	var v fields
	if !boundedJSON(decode64(raw), &v) {
		return nil
	}
	p := fields{"type": "vmess"}
	copyKeys(p, v, "ps:name add:server port id:uuid aid:alterId scy:cipher")
	q := fields{}
	copyKeys(q, v, "net:type type:headerType method host path tls:security sni alpn fp allowInsecure insecure serviceName mode extra authority pcs")
	if q["type"] == "http" {
		q["type"] = "tcp"
		q["headerType"] = "http"
	}
	if q["type"] == "grpc" && oneOf(str(q["headerType"]), "gun multi") {
		q["mode"] = q["headerType"]
		delete(q, "headerType")
	}
	if v, ok := q["extra"].(fields); ok {
		b, _ := json.Marshal(v)
		q["extra"] = string(b)
	}
	if !linkOptions(p, q) {
		return nil
	}
	return p
}

func pluginOptions(p fields, s string) {
	name, options, _ := strings.Cut(s, ";")
	if name == "obfs-local" || name == "simple-obfs" {
		name = "obfs"
	}
	o := fields{}
	for part := range strings.SplitSeq(options, ";") {
		k, v, ok := strings.Cut(part, "=")
		if k == "" {
			continue
		}
		if k == "obfs" {
			k = "mode"
		} else if k == "obfs-host" {
			k = "host"
		}
		if !ok {
			v = "true"
		}
		o[k] = v
	}
	if name == "v2ray-plugin" && o["mode"] == nil {
		o["mode"] = "websocket"
	}
	p["plugin"], p["plugin-opts"] = name, o
}

func ssrLink(raw string) fields {
	s, query, _ := strings.Cut(decode64(raw), "/?")
	a := strings.Split(strings.TrimSuffix(s, "/"), ":")
	if len(a) < 6 {
		return nil
	}
	i := len(a) - 5
	p := fields{"type": "ssr", "server": strings.Trim(strings.Join(a[:i], ":"), "[]"), "port": a[i], "protocol": a[i+1], "cipher": a[i+2], "obfs": a[i+3], "password": decode64(a[i+4])}
	q, err := url.ParseQuery(query)
	if err != nil {
		return nil
	}
	for k := range q {
		switch k {
		case "group":
		case "remarks", "obfsparam", "protoparam":
			v := decode64(q.Get(k))
			if v == "" && q.Get(k) != "" {
				return nil
			}
			p[map[string]string{"remarks": "name", "obfsparam": "obfs-param", "protoparam": "protocol-param"}[k]] = v
		default:
			return nil
		}
	}
	return p
}
