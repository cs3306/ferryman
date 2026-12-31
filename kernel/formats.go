package kernel

import (
	"strings"
	"time"
)

func sipProxy(v fields) fields {
	if str(v["plugin_args"]) != "" {
		return nil
	}
	p := fields{"type": "ss"}
	copyKeys(p, v, "remarks:name server server_port:port password method:cipher")
	if plugin := str(v["plugin"]); plugin != "" {
		pluginOptions(p, plugin+";"+str(v["plugin_opts"]))
	} else if str(v["plugin_opts"]) != "" {
		return nil
	}
	return p
}

func addresses(p fields, items []string) {
	for _, ip := range items {
		ip = strings.TrimSpace(ip)
		if ip == "" {
			continue
		}
		key := "ip"
		if strings.Contains(ip, ":") {
			key = "ipv6"
		}
		if p[key] != nil {
			p[key] = ""
			continue
		}
		p[key] = ip
	}
}

func singProxy(v fields) (fields, bool) {
	typ := str(v["type"])
	switch typ {
	case "selector", "urltest", "direct", "block", "dns", "group", "fallback", "load-balance":
		return nil, true
	case "shadowsocks":
		typ = "ss"
	case "shadowsocksr":
		typ = "ssr"
	case "socks":
		if version := str(v["version"]); version != "" && version != "5" {
			return nil, false
		}
		typ = "socks5"
	}
	// 要先经过另一个出口，单拿出来连不通
	if str(v["detour"]) != "" {
		return nil, false
	}
	p := fields{"type": typ}
	copyKeys(p, v, "tag:name server server_port:port password username uuid flow method:cipher "+
		"security:cipher alter_id:alterId packet_encoding:packet-encoding encryption protocol "+
		"protocol_param:protocol-param obfs_param:obfs-param")
	if n := str(v["network"]); v["network"] != nil {
		if n != "tcp" {
			return nil, false
		}
		p["udp"] = false
	}
	if v["tls"] != nil {
		if !oneOf(typ, "vless vmess socks5 http trojan hysteria2 tuic anytls") {
			return nil, false
		}
		t := obj(v["tls"])
		if t == nil || t["disable_sni"] == true || t["certificate"] != nil || t["certificate_path"] != nil || obj(t["ech"])["enabled"] == true {
			return nil, false
		}
		if oneOf(typ, "vless vmess socks5 http trojan") {
			p["tls"] = t["enabled"] == true
		} else if t["enabled"] != true {
			return nil, false
		}
		copyKeys(p, t, "server_name:sni insecure:skip-cert-verify alpn")
		u, r := obj(t["utls"]), obj(t["reality"])
		if u["enabled"] == true && str(u["fingerprint"]) == "" {
			u["fingerprint"] = "chrome"
		}
		if u["enabled"] == true {
			copyKeys(p, u, "fingerprint:client-fingerprint")
		}
		if r["enabled"] == true {
			o := fields{}
			copyKeys(o, r, "public_key:public-key short_id:short-id")
			p["reality-opts"] = o
		}
	}
	if v["transport"] != nil {
		if !oneOf(typ, "vless vmess trojan") {
			return nil, false
		}
		t := obj(v["transport"])
		switch t["type"] {
		case "ws", "httpupgrade":
			o := fields{}
			copyKeys(o, t, "path headers max_early_data:max-early-data early_data_header_name:early-data-header-name")
			if t["type"] == "httpupgrade" {
				o["v2ray-http-upgrade"] = true
			}
			if t["host"] != nil {
				h := obj(o["headers"])
				if h == nil {
					h = fields{}
				}
				h["Host"] = t["host"]
				o["headers"] = h
			}
			p["network"], p["ws-opts"] = "ws", o
		case "grpc":
			p["network"], p["grpc-opts"] = "grpc", fields{"grpc-service-name": str(t["service_name"])}
		default:
			return nil, false
		}
	}
	switch typ {
	case "http":
		copyKeys(p, v, "headers")
	case "ss":
		if plugin := str(v["plugin"]); plugin != "" {
			pluginOptions(p, plugin+";"+str(v["plugin_opts"]))
		} else if str(v["plugin_opts"]) != "" {
			return nil, false
		}
		if u := obj(v["udp_over_tcp"]); u != nil {
			copyKeys(p, u, "enabled:udp-over-tcp version:udp-over-tcp-version")
		} else {
			copyKeys(p, v, "udp_over_tcp:udp-over-tcp")
		}
	case "ssr":
		copyKeys(p, v, "obfs")
	case "hysteria2":
		if v["obfs"] != nil {
			o := obj(v["obfs"])
			if o == nil || o["type"] == nil {
				return nil, false
			}
			copyKeys(p, o, "type:obfs password:obfs-password")
		}
		copyKeys(p, v, "up_mbps:up down_mbps:down")
		if v["server_ports"] != nil {
			var ranges []string
			for _, r := range list(v["server_ports"]) {
				ranges = append(ranges, strings.ReplaceAll(str(r), ":", "-"))
			}
			p["ports"] = strings.Join(ranges, ",")
		}
		if !durationOption(p, v, "hop_interval", "hop-interval", time.Second) {
			return nil, false
		}
	case "tuic":
		copyKeys(p, v, "congestion_control:congestion-controller udp_relay_mode:udp-relay-mode udp_over_stream:udp-over-stream zero_rtt_handshake:reduce-rtt")
		if !durationOption(p, v, "heartbeat", "heartbeat-interval", time.Millisecond) {
			return nil, false
		}
	case "anytls":
		copyKeys(p, v, "min_idle_session:min-idle-session")
		for _, key := range []string{"idle_session_check_interval", "idle_session_timeout"} {
			if !durationOption(p, v, key, strings.ReplaceAll(key, "_", "-"), time.Second) {
				return nil, false
			}
		}
	case "wireguard":
		if v["system"] == true || v["system_interface"] == true {
			return nil, false
		}
		copyKeys(p, v, "private_key:private-key peer_public_key:public-key pre_shared_key:pre-shared-key reserved mtu")
		if v["peers"] != nil {
			peers := list(v["peers"])
			if len(peers) != 1 {
				return nil, false
			}
			peer := obj(peers[0])
			copyKeys(p, peer, "address:server port public_key:public-key pre_shared_key:pre-shared-key allowed_ips:allowed-ips persistent_keepalive_interval:persistent-keepalive reserved")
		}
		for _, k := range []string{"address", "local_address"} {
			for _, a := range list(v[k]) {
				addresses(p, []string{str(a)})
			}
			if a := str(v[k]); a != "" {
				addresses(p, []string{a})
			}
		}
	}
	return p, false
}

func durationOption(p, v fields, src, dst string, unit time.Duration) bool {
	if v[src] == nil {
		return true
	}
	d, err := time.ParseDuration(str(v[src]))
	if err != nil || d < 0 || d%unit != 0 {
		return false
	}
	p[dst] = int64(d / unit)
	return true
}
