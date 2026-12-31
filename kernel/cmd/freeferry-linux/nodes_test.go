//go:build linux

package main

import (
	"encoding/json"
	"strings"
	"testing"
)

const vless = `{"type":"vless","server":"example.com","port":443,"uuid":"b831381d-6324-4d53-ad4f-8cda48b30811","network":"ws","tls":true,"ws-opts":{"path":"/a","headers":{"Host":"example.com"}},"alpn":["h2","http/1.1"]}`

func TestFlattenAndEdit(t *testing.T) {
	m, _ := parseProxy(vless)
	got := map[string]Field{}
	for _, f := range flatten(m) {
		got[f.Key] = f
	}
	for k, want := range map[string]string{"server": "example.com", "port": "443", "tls": "true", "ws-opts.path": "/a", "ws-opts.headers.Host": "example.com", "alpn": "h2,http/1.1"} {
		if got[k].Value != want {
			t.Errorf("%s = %q, want %q", k, got[k].Value, want)
		}
	}
	out, err := applyFields(vless, map[string]string{"server": "new.example.org", "port": "8443", "ws-opts.path": "/b", "alpn": "h2", "type": "trojan"})
	if err != nil {
		t.Fatal(err)
	}
	m2, _ := parseProxy(out)
	if m2["server"] != "new.example.org" || m2["port"] != float64(8443) || m2["type"] != "vless" {
		t.Errorf("edit not applied or type changed: %v", m2)
	}
	if a, _ := m2["alpn"].([]any); len(a) != 1 || a[0] != "h2" {
		t.Errorf("alpn: %v", m2["alpn"])
	}
	if p := m2["ws-opts"].(map[string]any)["path"]; p != "/b" {
		t.Errorf("nested path: %v", p)
	}
}

func TestEditRejectsBadValuesAndRemovesEmpty(t *testing.T) {
	if _, err := applyFields(vless, map[string]string{"port": "abc"}); err == nil {
		t.Error("non-numeric port must be rejected")
	}
	if _, err := applyFields(vless, map[string]string{"port": "70000"}); err == nil {
		t.Error("port out of range must be rejected")
	}
	if _, err := applyFields(vless, map[string]string{"a..b": "x"}); err == nil {
		t.Error("malformed key must be rejected")
	}
	out, err := applyFields(vless, map[string]string{"ws-opts.headers.Host": ""})
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(out, `"headers"`) {
		t.Errorf("empty nested objects must be pruned: %s", out)
	}
}

func TestPasswordStaysString(t *testing.T) {
	base := `{"type":"trojan","server":"example.com","port":443,"password":"old","sni":"example.com"}`
	out, err := applyFields(base, map[string]string{"password": "123456"})
	if err != nil {
		t.Fatal(err)
	}
	m, _ := parseProxy(out)
	if m["password"] != "123456" {
		t.Errorf("password must stay a string, got %T %v", m["password"], m["password"])
	}
}

func TestManualNodeAndImportKeepsEdits(t *testing.T) {
	n, err := manualNode("trojan", "手动", map[string]string{"server": "example.com", "port": "443", "password": "123456"})
	if err != nil {
		t.Fatal(err)
	}
	if n.Protocol != "Trojan" || n.Name != "手动" {
		t.Errorf("%+v", n)
	}
	if _, err := manualNode("nope", "x", nil); err == nil {
		t.Error("unknown protocol must be rejected")
	}
	body := `{"proxies":[{"name":"A","type":"trojan","server":"a.example.com","port":443,"password":"p1"},{"name":"B","type":"trojan","server":"b.example.com","port":443,"password":"p2"}]}`
	var d Data
	if added, _, _, err := importNodes(&d, "s1", body); err != nil || added != 2 {
		t.Fatalf("first import: %d %v", added, err)
	}
	d.Nodes[0].Edited = true
	d.Nodes[0].Proxy = strings.Replace(d.Nodes[0].Proxy, "a.example.com", "edited.example.com", 1)
	// 订阅更新后 B 消失、A 不变：改过的 A 保留，没改的 B 删除。
	next := `{"proxies":[{"name":"A","type":"trojan","server":"a.example.com","port":443,"password":"p1"}]}`
	if _, kept, _, err := importNodes(&d, "s1", next); err != nil || kept != 1 || len(d.Nodes) != 1 {
		t.Fatalf("second import: kept=%d nodes=%d err=%v", kept, len(d.Nodes), err)
	}
	if !strings.Contains(d.Nodes[0].Proxy, "edited.example.com") {
		t.Error("edited node must survive refresh")
	}
	// 粘贴导入不会删除已有手动节点，重复粘贴不会重复添加。
	d.Nodes = append(d.Nodes, n)
	for i := 0; i < 2; i++ {
		if _, _, _, err := importNodes(&d, "", body); err != nil {
			t.Fatal(err)
		}
	}
	if len(d.Nodes) != 4 {
		t.Errorf("want 4 nodes (1 sub + 1 manual + 2 pasted), got %d", len(d.Nodes))
	}
}

func TestSettingsValidation(t *testing.T) {
	ok := defaults()
	if err := validateSettings(&ok); err != nil {
		t.Fatal(err)
	}
	for name, mut := range map[string]func(*Settings){
		"port":       func(s *Settings) { s.Port = 0 },
		"web lan":    func(s *Settings) { s.Web = "0.0.0.0:9099" },
		"dns":        func(s *Settings) { s.RemoteDNS = "ftp://x" },
		"probe http": func(s *Settings) { s.ProbeURLs = []string{"http://x.example"} },
	} {
		s := defaults()
		mut(&s)
		if validateSettings(&s) == nil {
			t.Errorf("%s must be rejected", name)
		}
	}
	b, _ := json.Marshal(defaults())
	if !strings.Contains(string(b), "7890") {
		t.Error("defaults missing")
	}
}
