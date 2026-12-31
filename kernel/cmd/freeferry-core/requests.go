//go:build !android

package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"strconv"
	"sync"

	"freeferry/kernel"
)

func (s *server) call(ctx context.Context, r request) (any, error) {
	session := s.session.Load()
	l := listener{func(v any) {
		if ctx.Err() == nil {
			s.emit(message{"id": r.ID, "on": v})
		}
	}}
	switch r.Do {
	case "hello":
		return message{"version": kernel.Version()}, nil
	case "read":
		body, err := kernel.Read(r.Body)
		return json.RawMessage(body), err
	case "fetch", "save":
		if !r.Via {
			session = nil
		}
		if r.Do == "save" {
			sum, err := kernel.SaveContext(ctx, session, r.URL, r.Path, r.Size, l)
			return message{"sha256": sum}, err
		}
		d, err := kernel.FetchContext(ctx, session, r.URL, r.Agent)
		if err != nil {
			return nil, err
		}
		return message{"body": d.Body, "name": d.Name, "used": d.Used, "total": d.Total, "expires": d.Expires}, nil
	case "helper":
		return message{"installed": s.helper != nil && s.helper.installed()}, nil
	case "install", "uninstall":
		if s.helper == nil {
			return nil, errors.New("helper")
		}
		return true, s.helper.manage(ctx, r.Do)
	case "start":
		return s.start(ctx, r)
	case "stop":
		return true, s.stop()
	case "running":
		return session.Running(), nil
	case "delay":
		ms, _ := session.DelayContext(ctx, r.URL, r.Timeout)
		return ms, nil
	case "get":
		return session.GetContext(ctx, r.URL, min(r.Max, maxLine))
	case "traffic":
		t := session.Traffic()
		return traffic(t.Down, t.Up), nil
	case "delays":
		if len(r.Nodes) == 0 || r.Nodes[0] != '[' {
			return nil, errors.New("invalid")
		}
		return true, kernel.NewTestContext(ctx).Delays(string(r.Nodes), r.URL, r.Parallel, r.Timeout, l)
	case "bandwidth":
		return true, kernel.NewTestContext(ctx).Bandwidth(r.Proxy, r.URL, r.Max, l)
	case "system":
		if r.On == nil || *r.On && (r.Port < 1 || r.Port > 65535) {
			return nil, errors.New("system-proxy")
		}
		port := 0
		if *r.On {
			port = r.Port
		}
		if s.proxy.Set(ctx, port) != nil {
			if ctx.Err() != nil {
				return nil, errors.New("canceled")
			}
			return nil, errors.New("system-proxy")
		}
		return true, nil
	default:
		return nil, errors.New("unknown")
	}
}

type stopped func()

func (f stopped) Stopped() { f() }

func (s *server) release() {
	if closeTun := s.tun.close; closeTun != nil {
		s.tun = tunnel{}
		closeTun()
	}
}

// 组件断线、退出时也会在请求处理器之外停机。
func (s *server) stop() (err error) {
	defer func() {
		if recover() != nil {
			err = errors.New("invalid")
		}
	}()
	defer s.release()
	s.onLoss = nil
	s.session.Load().Stop()
	return nil
}

func (s *server) start(ctx context.Context, r request) (any, error) {
	if r.Tun {
		s.onLoss = nil
		s.session.Load().Stop()
		if s.helper == nil {
			return nil, errors.New("tun")
		}
	} else if err := s.stop(); err != nil {
		return nil, err
	}
	if r.Port < 1 || r.Port > 65535 {
		return nil, errors.New("invalid")
	}
	fd := -1
	if r.Tun {
		if s.removing.Load() != 0 {
			return nil, errors.New("tun")
		}
		if s.tun.file == nil {
			t, err := s.helper.open(ctx)
			if err != nil {
				if ctx.Err() != nil {
					return nil, errors.New("canceled")
				}
				return nil, errors.New("tun")
			}
			s.tun = t
			// 初次启动失败要还卡。换节点失败仍保留原来的卡。
			defer func() {
				if s.onLoss == nil {
					s.release()
				}
			}()
		}
		fd = int(s.tun.file.Fd())
	}
	run := s.run + 1
	// 每个回调只认发起它的会话，迟到也不会带上下一次的序号。
	var next *kernel.Session
	notify := sync.OnceFunc(func() {
		// 正常完成时，入队 start 回应后才释放请求上下文。
		<-ctx.Done()
		if s.session.Load() == next {
			s.emit(message{"event": "stopped", "run": run})
		}
	})
	next = kernel.NewSession(stopped(notify))
	for port := r.Port; port <= min(r.Port+19, 65535); port++ {
		opts := fmt.Sprintf(`{"ProxyPort":%d,"BypassChina":%t,"TunFd":%d}`, port, r.BypassChina, fd)
		err := next.Start(r.Proxy, opts)
		if ctx.Err() != nil {
			next.Stop()
			return nil, errors.New("canceled")
		}
		if err == nil {
			s.run = run
			s.session.Store(next)
			s.onLoss = notify
			return message{"port": port, "run": run}, nil
		}
		if !occupied(port) {
			return nil, err
		}
	}
	return nil, errors.New("invalid")
}

// Start 把监听失败和节点配置错误都收成 invalid。
func occupied(port int) bool {
	addr := "127.0.0.1:" + strconv.Itoa(port)
	tcp, err := net.Listen("tcp4", addr)
	if err != nil {
		return true
	}
	defer tcp.Close()
	udp, err := net.ListenPacket("udp4", addr)
	if err != nil {
		return true
	}
	udp.Close()
	return false
}

type listener struct{ send func(any) }

func (l listener) Result(id string, ms int32) { l.send([2]any{id, ms}) }
func (l listener) Progress(bytes, ms int64)   { l.send(message{"bytes": bytes, "ms": ms}) }
func (l listener) Traffic(down, up int64)     { l.send(traffic(down, up)) }
func traffic(down, up int64) message          { return message{"down": down, "up": up} }
