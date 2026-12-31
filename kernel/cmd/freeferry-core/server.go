//go:build !android

package main

import (
	"context"
	"io"
	"os"
	"sync"
	"sync/atomic"
	"time"

	"freeferry/kernel"
)

const (
	maxPending   = 128
	restoreLimit = 5 * time.Second
)

type systemProxy interface {
	Set(context.Context, int) error
	Refresh(context.Context)
}

type monitor func(context.Context, func(message), chan<- struct{})

type component interface {
	installed() bool
	manage(context.Context, string) error
	open(context.Context) (tunnel, error)
}

type tunnel struct {
	file  *os.File
	lost  <-chan struct{}
	close func()
}

type server struct {
	helper   component
	tun      tunnel
	onLoss   func()
	removing atomic.Int32
	proxy    systemProxy
	session  atomic.Pointer[kernel.Session]
	run      int64
	emit     func(message)
	serial   chan func()

	mu     sync.Mutex
	active map[int64]context.CancelFunc
	bytes  int
}

func serve(parent context.Context, in io.Reader, out io.Writer, proxy systemProxy, watch monitor, h component) {
	ctx, stop := context.WithCancel(parent)
	defer stop()
	messages := make(chan message)
	s := &server{
		proxy:  proxy,
		helper: h,
		serial: make(chan func(), maxPending),
		active: make(map[int64]context.CancelFunc),
	}
	s.session.Store(kernel.NewSession(nil))
	s.emit = func(m message) {
		select {
		case messages <- m:
		case <-ctx.Done():
		}
	}
	go func() {
		defer stop()
		writeMessages(ctx, out, messages)
	}()
	done := make(chan struct{})
	go func() {
		defer close(done)
		startup, finish := context.WithTimeout(ctx, restoreLimit)
		_ = proxy.Set(startup, 0)
		finish()
		if ctx.Err() == nil {
			refresh := make(chan struct{}, 1)
			watch(ctx, s.emit, refresh)
			go func() {
				defer stop()
				readRequests(ctx, in, s.dispatcher(ctx))
			}()
			s.controls(ctx, refresh)
		}
		// 会话停机可能要等探测退出，不能占用代理还原的时间。
		stopped := make(chan struct{})
		go func() {
			defer close(stopped)
			s.stop()
		}()
		cleanup, cancel := context.WithTimeout(context.Background(), restoreLimit)
		defer cancel()
		_ = proxy.Set(cleanup, 0)
		<-stopped
	}()
	<-ctx.Done()
	select {
	case <-done:
	case <-time.After(restoreLimit):
	}
}

func (s *server) controls(ctx context.Context, refresh <-chan struct{}) {
	for ctx.Err() == nil {
		select {
		case <-ctx.Done():
			return
		case <-s.tun.lost:
			notify := s.onLoss
			s.stop()
			if notify != nil {
				notify()
			}
		case <-refresh:
			s.proxy.Refresh(ctx)
		case work := <-s.serial:
			work()
		}
	}
}

func (s *server) dispatcher(parent context.Context) func(request, int) {
	return func(r request, size int) {
		if r.invalid {
			s.emit(message{"id": r.ID, "error": "invalid"})
			return
		}
		s.mu.Lock()
		if r.Do == "cancel" {
			if cancel := s.active[r.Of]; cancel != nil {
				cancel()
			}
			s.mu.Unlock()
			s.emit(message{"id": r.ID, "ok": true})
			return
		}
		if s.active[r.ID] != nil {
			s.mu.Unlock()
			s.emit(message{"id": r.ID, "error": "invalid"})
			return
		}
		if len(s.active) >= maxPending || s.bytes+size > 4*maxLine {
			s.mu.Unlock()
			s.emit(message{"id": r.ID, "error": "too-large"})
			return
		}
		ctx, cancel := context.WithCancel(parent)
		s.active[r.ID] = cancel
		s.bytes += size
		s.mu.Unlock()
		finish := func() {
			cancel()
			s.mu.Lock()
			delete(s.active, r.ID)
			s.bytes -= size
			s.mu.Unlock()
		}
		work := func() {
			defer finish()
			s.respond(ctx, r)
		}
		switch r.Do {
		case "uninstall":
			// 只把还卡排进队列，等待密码时仍能操作普通会话。
			s.serial <- func() {
				if ctx.Err() == nil && s.tun.file != nil && s.stop() != nil {
					finish()
					s.emit(message{"id": r.ID, "error": "helper"})
					return
				}
				s.removing.Add(1)
				go work()
			}
		case "start", "stop", "system":
			s.serial <- work
		default:
			go work()
		}
	}
}

func (s *server) respond(ctx context.Context, r request) {
	reply := message{"id": r.ID}
	defer func() {
		if recover() != nil {
			reply = message{"id": r.ID, "error": "invalid"}
		}
		s.emit(reply)
	}()
	if r.Do == "uninstall" {
		defer s.removing.Add(-1)
	}
	if ctx.Err() != nil {
		reply["error"] = "canceled"
		return
	}
	result, err := s.call(ctx, r)
	if ctx.Err() != nil && r.Do != "start" && r.Do != "stop" && r.Do != "system" {
		reply["error"] = "canceled"
	} else if err != nil {
		reply["error"] = err.Error()
	} else {
		reply["ok"] = result
	}
}

// 注销和 EOF 共用 serve 的串行清理流程。系统不会一直等窗口返回。
func endSession(stop context.CancelFunc, done <-chan struct{}) {
	stop()
	select {
	case <-done:
	case <-time.After(4 * time.Second):
	}
}
