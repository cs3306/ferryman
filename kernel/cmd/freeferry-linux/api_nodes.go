//go:build linux

package main

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"

	"freeferry/kernel"
)

func (a *App) newNode(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Protocol, Name string
		Fields         map[string]string
	}
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	n, err := manualNode(in.Protocol, in.Name, in.Fields)
	if err != nil {
		reply(w, nil, err)
		return
	}
	err = a.store.update(func(d *Data) error { d.Nodes = append(d.Nodes, n); return nil })
	reply(w, map[string]string{"id": n.ID}, err)
}

func (a *App) getNode(w http.ResponseWriter, r *http.Request) {
	d := a.store.snapshot()
	n := d.node(r.PathValue("id"))
	if n == nil {
		reply(w, nil, fail(404, "没有这个节点"))
		return
	}
	m, err := parseProxy(n.Proxy)
	if err != nil {
		reply(w, nil, err)
		return
	}
	var list []kernel.Protocol
	json.Unmarshal([]byte(kernel.Protocols()), &list)
	have := map[string]bool{}
	fields := flatten(m)
	for _, f := range fields {
		have[f.Key] = true
	}
	t, _ := m["type"].(string)
	known := []string{}
	for _, p := range list {
		if p.Type == t {
			for _, k := range p.Keys {
				if !have[k] {
					known = append(known, k)
				}
			}
		}
	}
	reply(w, map[string]any{"id": n.ID, "name": n.Name, "protocol": n.Protocol, "type": t, "fields": fields, "known": known, "edited": n.Edited, "sub": n.Sub}, nil)
}

func (a *App) putNode(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Name   *string
		Fields map[string]string
	}
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	err := a.store.update(func(d *Data) error {
		n := d.node(r.PathValue("id"))
		if n == nil {
			return fail(404, "没有这个节点")
		}
		if len(in.Fields) > 0 {
			p, err := applyFields(n.Proxy, in.Fields)
			if err != nil {
				return err
			}
			if p != n.Proxy {
				n.Proxy, n.Edited = p, true
			}
		}
		if in.Name != nil {
			if name := strings.TrimSpace(*in.Name); name != "" && name != n.Name {
				n.Name, n.Edited = name, true
			}
		}
		return nil
	})
	reply(w, map[string]bool{"ok": err == nil}, err)
}

func (a *App) resetNode(w http.ResponseWriter, r *http.Request) {
	err := a.store.update(func(d *Data) error {
		n := d.node(r.PathValue("id"))
		if n == nil {
			return fail(404, "没有这个节点")
		}
		if n.Orig == "" {
			return fail(400, "这个节点是手动添加的，没有可还原的原始内容")
		}
		n.Proxy, n.Edited = n.Orig, false
		return nil
	})
	reply(w, map[string]bool{"ok": err == nil}, err)
}

func (a *App) delNode(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	err := a.store.update(func(d *Data) error {
		for i, n := range d.Nodes {
			if n.ID == id {
				d.Nodes = append(d.Nodes[:i], d.Nodes[i+1:]...)
				if d.Settings.Selected == id {
					d.Settings.Selected = ""
				}
				return nil
			}
		}
		return fail(404, "没有这个节点")
	})
	reply(w, map[string]bool{"ok": err == nil}, err)
}

func (a *App) delays(w http.ResponseWriter, r *http.Request) {
	var in struct{ Nodes []string }
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	d := a.store.snapshot()
	var list []Node
	for _, n := range d.Nodes {
		if len(in.Nodes) == 0 || contains(in.Nodes, n.ID) {
			list = append(list, n)
		}
	}
	if len(list) == 0 {
		reply(w, nil, fail(400, "没有可测的节点"))
		return
	}
	if !a.exclusive(w) {
		return
	}
	defer func() { <-a.busy }()
	ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
	defer cancel()
	res, err := Delays(ctx, list, d.Settings.ProbeURLs)
	if err != nil && len(res) == 0 {
		reply(w, nil, errors.New("测速失败"))
		return
	}
	reply(w, res, nil)
}
