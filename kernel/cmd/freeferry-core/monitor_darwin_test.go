package main

import (
	"context"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"golang.org/x/net/route"
	"golang.org/x/sys/unix"
)

func TestDefaultRoutes(t *testing.T) {
	v4, v6 := &route.Inet4Addr{}, &route.Inet6Addr{}
	gw := &route.Inet4Addr{IP: [4]byte{192, 168, 0, 1}}
	r := defaults([]route.Message{
		&route.RouteMessage{Index: 5, Flags: unix.RTF_UP, Addrs: []route.Addr{v4, gw, v4}},
		&route.RouteMessage{Index: 6, Flags: unix.RTF_UP, Addrs: []route.Addr{v6, nil, v6}},
		&route.RouteMessage{Index: 7, Flags: unix.RTF_UP | unix.RTF_IFSCOPE, Addrs: []route.Addr{v4, gw, v4}},
		&route.RouteMessage{Index: 8, Flags: unix.RTF_UP, Addrs: []route.Addr{v4, gw, &route.Inet4Addr{IP: [4]byte{128}}}},
	})
	if r[0].index != 5 || r[0].next != ip(gw) || r[1].index != 6 {
		t.Fatal("default route selection")
	}
}

func TestNetworkAndWake(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithCancel(t.Context())
		defer cancel()
		refresh, changes := make(chan struct{}, 1), make(chan struct{}, 1)
		events := make(chan message, 4)
		var drift atomic.Int64
		var current routes
		watchChanges(ctx, func(m message) { events <- m }, refresh, changes,
			func() (routes, error) { return current, nil }, func() time.Duration { return time.Duration(drift.Load()) })
		synctest.Wait()
		if len(events) != 1 || (<-events)["up"] != false {
			t.Fatal("initial")
		}
		current[0].index = 2
		notify(changes)
		time.Sleep(400 * time.Millisecond)
		current[0].index = 3
		notify(changes)
		time.Sleep(400 * time.Millisecond)
		if len(events) != 0 {
			t.Fatal("not debounced")
		}
		time.Sleep(150 * time.Millisecond)
		synctest.Wait()
		if len(events) != 1 || (<-events)["up"] != true || len(refresh) != 1 {
			t.Fatal("network")
		}
		drift.Store(int64(time.Minute))
		time.Sleep(6 * time.Second)
		synctest.Wait()
		if len(events) != 1 || (<-events)["event"] != "wake" {
			t.Fatal("wake")
		}
	})
}
