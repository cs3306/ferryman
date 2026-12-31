//go:build linux

package main

import (
	"context"
	"encoding/json"
	"errors"
	"sync"
	"time"

	"freeferry/kernel"
)

type Engine struct {
	mu      sync.Mutex
	sess    *kernel.Session
	nodeID  string
	since   time.Time
	lastErr string
	sys     *sysProxy
	dir     string
}

type Status struct {
	Running     bool   `json:"running"`
	NodeID      string `json:"nodeId"`
	Since       int64  `json:"since"`
	Port        int    `json:"port"`
	SystemProxy string `json:"systemProxy"` // off on unsupported failed
	Error       string `json:"error,omitempty"`
	Down        int64  `json:"down"`
	Up          int64  `json:"up"`
}

type stopped struct{ e *Engine }

func (s stopped) Stopped() {
	s.e.mu.Lock()
	defer s.e.mu.Unlock()
	if s.e.nodeID != "" {
		s.e.lastErr = "内核意外停止了"
		s.e.nodeID = ""
		s.e.sys.restore()
	}
}

func newEngine(dir string) *Engine {
	e := &Engine{dir: dir, sys: &sysProxy{dir: dir}}
	e.sess = kernel.NewSession(stopped{e})
	// 上次异常退出没来得及还原系统代理的话，先还原。
	e.sys.restore()
	return e
}

func startOptions(s Settings) (string, error) {
	b, err := json.Marshal(map[string]any{
		"ProxyPort": s.Port, "BypassChina": s.BypassChina,
		"RemoteDNS": s.RemoteDNS, "DirectDNS": s.DirectDNS, "BootstrapDNS": s.BootstrapDNS,
	})
	return string(b), err
}

func (e *Engine) Start(n Node, s Settings) error {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.stopLocked()
	opts, err := startOptions(s)
	if err != nil {
		return err
	}
	if err := e.sess.Start(n.Proxy, opts); err != nil {
		e.lastErr = "启动失败：节点或设置不被内核接受（检查端口是否被占用、DNS 写法）"
		return errors.New(e.lastErr)
	}
	e.nodeID, e.since, e.lastErr = n.ID, time.Now(), ""
	if s.SystemProxy {
		if err := e.sys.set(s.Port); err != nil && !errors.Is(err, errNoDesktop) {
			e.lastErr = "代理已启动，但设置系统代理失败：" + err.Error()
		}
	}
	return nil
}

func (e *Engine) stopLocked() {
	e.sess.Stop()
	e.sys.restore()
	e.nodeID, e.lastErr = "", ""
}

func (e *Engine) Stop() {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.stopLocked()
}

func (e *Engine) Status(s Settings) Status {
	e.mu.Lock()
	defer e.mu.Unlock()
	st := Status{Running: e.nodeID != "", NodeID: e.nodeID, Port: s.Port, Error: e.lastErr, SystemProxy: e.sys.state()}
	if st.Running {
		st.Since = e.since.Unix()
		t := e.sess.Traffic()
		st.Down, st.Up = t.Down, t.Up
	}
	return st
}

// delayRecv 收集批量测延迟的结果。
type delayRecv struct {
	mu  sync.Mutex
	out map[string]int32
}

func (r *delayRecv) Result(id string, ms int32) {
	r.mu.Lock()
	r.out[id] = ms
	r.mu.Unlock()
}

// Delays 并发测一批节点，返回 id 到毫秒的映射；-1 是不通，-2 是被服务器拒绝。
func Delays(ctx context.Context, nodes []Node, urls []string) (map[string]int32, error) {
	type cand struct {
		ID    string          `json:"id"`
		Proxy json.RawMessage `json:"proxy"`
	}
	list := make([]cand, 0, len(nodes))
	for _, n := range nodes {
		list = append(list, cand{n.ID, json.RawMessage(n.Proxy)})
	}
	b, err := json.Marshal(list)
	if err != nil {
		return nil, err
	}
	res := map[string]int32{}
	for _, u := range urls {
		r := &delayRecv{out: map[string]int32{}}
		if err := kernel.NewTestContext(ctx).Delays(string(b), u, 8, 6000, r); err != nil {
			return res, err
		}
		for id, ms := range r.out {
			if old, ok := res[id]; !ok || old < 0 && ms >= 0 {
				res[id] = ms
			}
		}
		// 第一个地址全部通就不用试后面的；有不通的再用备用地址补一次。
		var retry []cand
		for _, c := range list {
			if res[c.ID] < 0 {
				retry = append(retry, c)
			}
		}
		if len(retry) == 0 {
			break
		}
		list = retry
		if b, err = json.Marshal(list); err != nil {
			return res, err
		}
	}
	return res, nil
}

// Fetch 先直连拉订阅，直连不通且代理正在运行时再走代理。
func (e *Engine) Fetch(ctx context.Context, url, ua string) (*kernel.Download, error) {
	d, err := kernel.FetchContext(ctx, nil, url, ua)
	if err == nil {
		return d, nil
	}
	e.mu.Lock()
	running := e.nodeID != ""
	e.mu.Unlock()
	if running {
		return kernel.FetchContext(ctx, e.sess, url, ua)
	}
	return nil, err
}
