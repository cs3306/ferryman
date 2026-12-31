package kernel

import "testing"

func TestDNSDefaultsAndOverride(t *testing.T) {
	if got, ok := (options{}).dns(); !ok || got != defaultDNS() {
		t.Fatalf("empty options must give defaults, got %+v %v", got, ok)
	}
	got, ok := (options{RemoteDNS: "tcp://9.9.9.9", BootstrapDNS: "https+local://dns.example/dns-query"}).dns()
	if !ok || got.Remote != "tcp://9.9.9.9" || got.Direct != defaultDNS().Direct || got.Bootstrap != "https+local://dns.example/dns-query" {
		t.Fatalf("override failed: %+v %v", got, ok)
	}
	for _, bad := range []string{"ftp://1.1.1.1", "tcp://", "tcp://a b", "tcp://u@1.1.1.1", "x\ny", "https+local://exa mple/"} {
		if _, ok := (options{RemoteDNS: bad}).dns(); ok {
			t.Errorf("%q must be rejected", bad)
		}
	}
	for _, good := range []string{"1.1.1.1", "localhost", "tcp://[2606:4700::1111]", "udp://8.8.8.8:53", "https://dns.google/dns-query"} {
		if !ValidDNS(good) {
			t.Errorf("%q must be accepted", good)
		}
	}
}

func TestRoutesUseConfiguredDNS(t *testing.T) {
	d, _ := routesWith(true, DNSSettings{Remote: "tcp://9.9.9.9", Direct: "tcp://119.29.29.29", Bootstrap: "1.1.1.1"})
	if len(d.Servers) != 2 {
		t.Fatalf("servers=%d", len(d.Servers))
	}
	if d.Servers[0].Address.String() != "9.9.9.9" && d.Servers[0].Address.String() != "tcp://9.9.9.9" {
		t.Errorf("remote not applied: %v", d.Servers[0].Address)
	}
}

func TestProtocolsAndCheck(t *testing.T) {
	if Protocols() == "[]" || Check("{}") == nil || Check("not json") == nil {
		t.Fatal("Protocols must list types and Check must reject garbage")
	}
}
