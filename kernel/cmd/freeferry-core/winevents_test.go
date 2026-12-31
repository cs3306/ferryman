//go:build darwin || windows

package main

import (
	"context"
	"io"
	"net/netip"
	"slices"
	"testing"
	"testing/synctest"
	"time"
)

func TestWinRoutes(t *testing.T) {
	ip := netip.MustParseAddr
	defaults := []winRoute{
		{4, ip("192.0.2.1"), 20},
		{1, ip("192.0.2.3"), 30},
		{5, ip("192.0.2.4"), 20},
		{3, ip("fe80::1"), 10},
	}
	addresses := map[int][]netip.Addr{4: {ip("192.0.2.8"), ip("192.0.2.7")}, 3: {ip("2001:db8::2")}}
	current := bestRoutes(defaults, addresses)
	if current[0].index != 4 || current[1].index != 3 {
		t.Fatal("默认出口")
	}
	slices.Reverse(defaults)
	slices.Reverse(addresses[4])
	addresses[1] = []netip.Addr{ip("192.0.2.19")}
	if bestRoutes(defaults, addresses) != current {
		t.Fatal("枚举顺序或无关接口变化不应触发事件")
	}
	addresses[4][1] = ip("192.0.2.9")
	if bestRoutes(defaults, addresses) == current {
		t.Fatal("本机地址变化")
	}
}

func TestWinNetworkEvents(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithCancel(t.Context())
		defer cancel()
		changes, refresh, wake := make(chan struct{}, 1), make(chan struct{}, 1), make(chan struct{}, 1)
		events := make(chan message, 8)
		reads, invalidations := make(chan struct{}, 3), make(chan struct{}, 3)
		current := routes{{index: 1}}
		n := networkEvents{changes: changes, wake: wake,
			read:       func() (routes, error) { notify(reads); return current, nil },
			invalidate: func() { notify(invalidations) },
		}
		n.watch(ctx, func(m message) { events <- m }, refresh)
		time.Sleep(time.Hour)
		if len(reads) != 1 || len(events) != 1 || (<-events)["up"] != true {
			t.Fatal("首发或空闲轮询")
		}
		notify(changes)
		time.Sleep(400 * time.Millisecond)
		notify(changes)
		time.Sleep(400 * time.Millisecond)
		if len(invalidations) != 2 || len(reads) != 1 {
			t.Fatal("应立即失效，合并后再读")
		}
		time.Sleep(200 * time.Millisecond)
		synctest.Wait()
		if len(reads) != 2 || len(events) != 0 || len(refresh) != 1 {
			t.Fatal("相同出口只刷新代理")
		}
		current[0].local = "192.0.2.21"
		notify(changes)
		time.Sleep(time.Second)
		if len(events) != 1 || (<-events)["up"] != true {
			t.Fatal("本机地址变化")
		}
		current = routes{}
		notify(wake)
		time.Sleep(time.Second)
		if len(events) != 2 || (<-events)["event"] != "wake" || (<-events)["up"] != false {
			t.Fatal("唤醒后应检查网络")
		}
	})
}

func TestSessionEndAndEOF(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, stop := context.WithCancel(t.Context())
		defer stop()
		in, input := io.Pipe()
		defer in.Close()
		restoring, release := make(chan struct{}), make(chan struct{})
		ready, done := make(chan struct{}), make(chan struct{})
		p := &fakeProxy{}
		p.set = func(context.Context, int) error {
			if len(p.ports) > 1 {
				close(restoring)
				<-release
			}
			return nil
		}
		go func() {
			defer close(done)
			serve(ctx, in, io.Discard, p, func(context.Context, func(message), chan<- struct{}) { close(ready) }, nil)
		}()
		<-ready
		input.Close()
		<-restoring
		returned := make(chan struct{})
		go func() { defer close(returned); endSession(stop, done) }()
		time.Sleep(time.Second)
		select {
		case <-returned:
			t.Fatal("系统消息过早返回")
		default:
		}
		close(release)
		<-returned
		<-done
		if !slices.Equal(p.ports, []int{0, 0}) {
			t.Fatal("应只有启动和退出两次还原")
		}
	})
}

func TestEndSessionDeadline(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, stop := context.WithCancel(t.Context())
		start := time.Now()
		endSession(stop, make(chan struct{}))
		if ctx.Err() == nil || time.Since(start) != 4*time.Second {
			t.Fatal("注销等待超时")
		}
	})
}

func TestWinNoHelper(t *testing.T) {
	c := connect(t, &fakeProxy{})
	c.send(`{"id":1,"do":"helper"}`)
	c.want(`{"id":1,"ok":{"installed":false}}`)
	c.send(`{"id":2,"do":"install"}`)
	c.want(`{"error":"helper","id":2}`)
	c.send(`{"id":3,"do":"uninstall"}`)
	c.want(`{"error":"helper","id":3}`)
	c.send(`{"id":4,"do":"start","port":7890,"tun":true}`)
	c.want(`{"error":"tun","id":4}`)
}

func TestEndSessionDuringRequest(t *testing.T) {
	ctx, stop := context.WithCancel(t.Context())
	defer stop()
	in, input := io.Pipe()
	defer in.Close()
	defer input.Close()
	started, done := make(chan struct{}), make(chan struct{})
	p := &fakeProxy{set: func(ctx context.Context, port int) error {
		if port != 0 {
			close(started)
			<-ctx.Done()
			return ctx.Err()
		}
		return nil
	}}
	go func() {
		defer close(done)
		serve(ctx, in, io.Discard, p, func(context.Context, func(message), chan<- struct{}) {}, nil)
	}()
	if _, err := io.WriteString(input, `{"id":1,"do":"system","on":true,"port":7777}`+"\n"); err != nil {
		t.Fatal(err)
	}
	await(t, started)
	endSession(stop, done)
	select {
	case <-done:
	default:
		t.Fatal("注销返回时还没还原")
	}
	if !slices.Equal(p.ports, []int{0, 7777, 0}) {
		t.Fatal("退出还原顺序")
	}
}
