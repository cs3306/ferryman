//go:build linux

package main

import (
	"encoding/json"
	"net"
	"net/http"
	"net/url"
	"strings"

	"freeferry/kernel"
)

type nodeRow struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Protocol string `json:"protocol"`
	Server   string `json:"server"`
	Port     int    `json:"port"`
	Sub      string `json:"sub"`
	Edited   bool   `json:"edited"`
}

func (a *App) state(w http.ResponseWriter, r *http.Request) {
	d := a.store.snapshot()
	if d.Subs == nil {
		d.Subs = []Sub{}
	}
	rows := make([]nodeRow, 0, len(d.Nodes))
	for _, n := range d.Nodes {
		srv, port := summary(n)
		rows = append(rows, nodeRow{n.ID, n.Name, n.Protocol, srv, port, n.Sub, n.Edited})
	}
	for i := range d.Subs {
		d.Subs[i].URL = maskURL(d.Subs[i].URL)
	}
	def := kernel.DefaultDNS()
	reply(w, map[string]any{
		"version": kernel.Version(), "settings": d.Settings, "subs": d.Subs, "nodes": rows,
		"status":   a.eng.Status(d.Settings),
		"defaults": map[string]any{"settings": defaults(), "dns": map[string]string{"remote": def.Remote, "direct": def.Direct, "bootstrap": def.Bootstrap}},
	}, nil)
}

// 订阅链接里常带密钥，界面上只显示域名。
func maskURL(s string) string {
	u, err := url.Parse(s)
	if err != nil || u.Host == "" {
		return "（无法显示）"
	}
	return u.Scheme + "://" + u.Host + "/…"
}

func (a *App) putSettings(w http.ResponseWriter, r *http.Request) {
	var in map[string]json.RawMessage
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	err := a.store.update(func(d *Data) error {
		cur, _ := json.Marshal(d.Settings)
		var merged map[string]json.RawMessage
		json.Unmarshal(cur, &merged)
		for k, v := range in {
			if _, ok := merged[k]; !ok {
				return fail(400, "没有这个设置项："+k)
			}
			merged[k] = v
		}
		b, _ := json.Marshal(merged)
		var st Settings
		if err := json.Unmarshal(b, &st); err != nil {
			return fail(400, "设置项的类型不对")
		}
		if err := validateSettings(&st); err != nil {
			return err
		}
		d.Settings = st
		return nil
	})
	if err != nil {
		reply(w, nil, err)
		return
	}
	reply(w, map[string]bool{"ok": true}, nil)
}

func validateSettings(s *Settings) error {
	if s.Port < 1 || s.Port > 65535 {
		return fail(400, "代理端口要在 1 到 65535 之间")
	}
	host, port, err := net.SplitHostPort(s.Web)
	if err != nil || port == "" {
		return fail(400, "网页监听地址要写成 127.0.0.1:端口")
	}
	if ip := net.ParseIP(host); host != "localhost" && (ip == nil || !ip.IsLoopback()) {
		return fail(400, "网页只允许监听本机回环地址（127.0.0.1 或 ::1）")
	}
	for _, d := range []string{s.RemoteDNS, s.DirectDNS, s.BootstrapDNS} {
		if d != "" && !kernel.ValidDNS(d) {
			return fail(400, "DNS 地址写法不对："+d+"（例如 tcp://1.1.1.1 或 https+local://223.5.5.5/dns-query）")
		}
	}
	if len(s.ProbeURLs) == 0 || len(s.ProbeURLs) > 5 {
		return fail(400, "测速地址要有 1 到 5 个")
	}
	for _, u := range s.ProbeURLs {
		if p, err := url.Parse(u); err != nil || p.Scheme != "https" || p.Host == "" {
			return fail(400, "测速地址必须是 https 链接："+u)
		}
	}
	if len(s.UserAgent) > 100 || strings.ContainsAny(s.UserAgent, "\r\n") {
		return fail(400, "User-Agent 不合法")
	}
	return nil
}

func (a *App) start(w http.ResponseWriter, r *http.Request) {
	var in struct{ Node string }
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	d := a.store.snapshot()
	id := in.Node
	if id == "" {
		id = d.Settings.Selected
	}
	n := d.node(id)
	if n == nil {
		reply(w, nil, fail(404, "没有选中的节点，先选一个"))
		return
	}
	if id != d.Settings.Selected {
		a.store.update(func(d *Data) error { d.Settings.Selected = id; return nil })
	}
	if err := a.eng.Start(*n, d.Settings); err != nil {
		reply(w, nil, err)
		return
	}
	reply(w, a.eng.Status(d.Settings), nil)
}

func (a *App) stop(w http.ResponseWriter, r *http.Request) {
	a.eng.Stop()
	reply(w, a.eng.Status(a.store.snapshot().Settings), nil)
}
