package kernel

import (
	"strings"
	"sync/atomic"
	"unicode"
)

// DNSSettings 是内核用到的三个解析器地址。写法与 Xray 的 DNS 服务器地址一致，
// 例如 "tcp://1.1.1.1"、"https+local://223.5.5.5/dns-query"、"1.1.1.1"、"localhost"。
// 空字符串表示用默认值；默认值只放在这里一处，调用方可以随时覆盖。
type DNSSettings struct {
	// Remote 经代理节点查询，用于境外域名。
	Remote string
	// Direct 直连查询，用于中国大陆域名（打开“中国大陆网站直连”时才用）。
	Direct string
	// Bootstrap 在节点还没连上时解析节点自己的域名，不走代理。
	Bootstrap string
}

// DefaultDNS 返回内置默认值，供界面显示“默认是什么”。
func DefaultDNS() DNSSettings { return defaultDNS() }

func defaultDNS() DNSSettings {
	return DNSSettings{Remote: "tcp://1.1.1.1", Direct: "tcp://223.5.5.5", Bootstrap: "https+local://223.5.5.5/dns-query"}
}

var activeDNS atomic.Pointer[DNSSettings]

func currentDNS() DNSSettings {
	if c := activeDNS.Load(); c != nil {
		return *c
	}
	return defaultDNS()
}

func setDNS(c DNSSettings) { activeDNS.Store(&c) }

var dnsSchemes = map[string]bool{"tcp": true, "udp": true, "tcp+local": true, "udp+local": true, "https": true, "https+local": true, "quic+local": true, "h2c": true, "h2c+local": true}

// ValidDNS 检查一个 DNS 地址的写法是否可用。
func ValidDNS(address string) bool {
	if address == "" || len(address) > 253 || strings.IndexFunc(address, func(r rune) bool { return unicode.IsControl(r) || unicode.IsSpace(r) }) >= 0 {
		return false
	}
	scheme, rest, ok := strings.Cut(address, "://")
	if !ok {
		return address == "localhost" || validServer(address)
	}
	if !dnsSchemes[scheme] {
		return false
	}
	host, _, _ := strings.Cut(rest, "/")
	if strings.Contains(host, "@") {
		return false
	}
	if h, _, found := strings.Cut(strings.TrimPrefix(host, "["), "]"); found {
		host = h
	} else if i := strings.LastIndex(host, ":"); i > 0 && !strings.Contains(host[:i], ":") {
		host = host[:i]
	}
	return validServer(host)
}

func (o options) dns() (DNSSettings, bool) {
	c := defaultDNS()
	for _, p := range []struct {
		in  string
		out *string
	}{{o.RemoteDNS, &c.Remote}, {o.DirectDNS, &c.Direct}, {o.BootstrapDNS, &c.Bootstrap}} {
		if p.in == "" {
			continue
		}
		if !ValidDNS(p.in) {
			return c, false
		}
		*p.out = p.in
	}
	return c, true
}
