//go:build linux

package main

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"time"
)

func (a *App) exclusive(w http.ResponseWriter) bool {
	select {
	case a.busy <- struct{}{}:
		return true
	default:
		reply(w, nil, fail(409, "还有一项耗时的操作没做完，稍后再试"))
		return false
	}
}

func (a *App) fetchInto(ctx context.Context, subID string) (added, kept, skipped int, err error) {
	d := a.store.snapshot()
	var s *Sub
	for i := range d.Subs {
		if d.Subs[i].ID == subID {
			s = &d.Subs[i]
		}
	}
	if s == nil {
		return 0, 0, 0, fail(404, "没有这个订阅")
	}
	ctx, cancel := context.WithTimeout(ctx, 40*time.Second)
	defer cancel()
	dl, err := a.eng.Fetch(ctx, s.URL, d.Settings.UserAgent)
	if err != nil {
		return 0, 0, 0, errors.New("订阅拉不下来：" + err.Error())
	}
	err = a.store.update(func(d *Data) error {
		var e error
		added, kept, skipped, e = importNodes(d, subID, dl.Body)
		if e != nil {
			return e
		}
		for i := range d.Subs {
			if d.Subs[i].ID == subID {
				d.Subs[i].Updated, d.Subs[i].Used, d.Subs[i].Total, d.Subs[i].Expires = time.Now().Unix(), dl.Used, dl.Total, dl.Expires
				if dl.Name != "" && (d.Subs[i].Name == "" || d.Subs[i].Name == "订阅") {
					d.Subs[i].Name = dl.Name
				}
			}
		}
		return nil
	})
	return
}

func (a *App) addSub(w http.ResponseWriter, r *http.Request) {
	var in struct{ URL, Name string }
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	u, err := url.Parse(strings.TrimSpace(in.URL))
	if err != nil || u.Host == "" || u.Scheme != "https" && u.Scheme != "http" || u.User != nil {
		reply(w, nil, fail(400, "订阅链接要是 http(s) 开头，且不能带账号密码"))
		return
	}
	if !a.exclusive(w) {
		return
	}
	defer func() { <-a.busy }()
	id := shortID("sub", u.String())
	name := strings.TrimSpace(in.Name)
	if name == "" {
		name = "订阅"
	}
	err = a.store.update(func(d *Data) error {
		for _, s := range d.Subs {
			if s.ID == id {
				return fail(409, "这个订阅已经添加过了")
			}
		}
		d.Subs = append(d.Subs, Sub{ID: id, Name: name, URL: u.String()})
		return nil
	})
	if err != nil {
		reply(w, nil, err)
		return
	}
	added, kept, skipped, err := a.fetchInto(r.Context(), id)
	if err != nil {
		a.store.update(func(d *Data) error {
			for i, s := range d.Subs {
				if s.ID == id {
					d.Subs = append(d.Subs[:i], d.Subs[i+1:]...)
					break
				}
			}
			return nil
		})
	}
	reply(w, map[string]any{"id": id, "added": added, "kept": kept, "skipped": skipped}, err)
}

func (a *App) refreshSubs(w http.ResponseWriter, r *http.Request) {
	if !a.exclusive(w) {
		return
	}
	defer func() { <-a.busy }()
	var added, kept, skipped int
	failed := []string{}
	for _, s := range a.store.snapshot().Subs {
		ad, ke, sk, err := a.fetchInto(r.Context(), s.ID)
		if err != nil {
			failed = append(failed, s.Name+"："+err.Error())
			continue
		}
		added, kept, skipped = added+ad, kept+ke, skipped+sk
	}
	reply(w, map[string]any{"added": added, "kept": kept, "skipped": skipped, "failed": failed}, nil)
}

func (a *App) delSub(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	err := a.store.update(func(d *Data) error {
		subs := d.Subs[:0:0]
		for _, s := range d.Subs {
			if s.ID != id {
				subs = append(subs, s)
			}
		}
		if len(subs) == len(d.Subs) {
			return fail(404, "没有这个订阅")
		}
		d.Subs = subs
		// 改过的节点不跟着删，变成手动节点。
		nodes := d.Nodes[:0:0]
		for _, n := range d.Nodes {
			if n.Sub != id {
				nodes = append(nodes, n)
			} else if n.Edited {
				n.Sub, n.Origin = "", ""
				nodes = append(nodes, n)
			}
		}
		d.Nodes = nodes
		return nil
	})
	reply(w, map[string]bool{"ok": err == nil}, err)
}

func (a *App) importText(w http.ResponseWriter, r *http.Request) {
	var in struct{ Body string }
	if err := decode(r, &in); err != nil {
		reply(w, nil, err)
		return
	}
	var added, kept, skipped int
	err := a.store.update(func(d *Data) error {
		var e error
		added, kept, skipped, e = importNodes(d, "", in.Body)
		return e
	})
	reply(w, map[string]int{"added": added, "kept": kept, "skipped": skipped}, err)
}
