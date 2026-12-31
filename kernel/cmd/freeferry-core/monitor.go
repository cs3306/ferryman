//go:build darwin || windows

package main

import (
	"context"
	"net/netip"
	"time"
)

type gateway struct {
	index int
	next  netip.Addr
	local string
}

type routes [2]gateway

func notify(ch chan<- struct{}) {
	select {
	case ch <- struct{}{}:
	default:
	}
}

type networkEvents struct {
	changes, wake <-chan struct{}
	read          func() (routes, error)
	drift         func() time.Duration
	invalidate    func()
}

func (n networkEvents) watch(ctx context.Context, emit func(message), refresh chan<- struct{}) {
	current, _ := n.read()
	send := func() { emit(message{"event": "network", "up": current != (routes{})}) }
	send()
	go func() {
		var last time.Duration
		var clock, rescan <-chan time.Time
		var scan *time.Ticker
		if n.drift != nil {
			last = n.drift()
			tick := time.NewTicker(3 * time.Second)
			defer tick.Stop()
			// macOS 仅新增服务时可能没有路由消息。
			scan = time.NewTicker(time.Minute)
			defer scan.Stop()
			clock, rescan = tick.C, scan.C
		}
		timer := time.NewTimer(0)
		timer.Stop()
		defer timer.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case _, ok := <-n.changes:
				if n.invalidate != nil {
					n.invalidate()
				}
				if !ok {
					n.changes = nil
					if scan != nil {
						scan.Reset(15 * time.Second)
					}
				}
			case <-n.wake:
				emit(message{"event": "wake"})
			case <-clock:
				d := n.drift()
				woke := d-last > 2*time.Second
				last = d
				if !woke {
					continue
				}
				emit(message{"event": "wake"})
			case <-rescan:
			case <-timer.C:
				if r, err := n.read(); err == nil && r != current {
					current = r
					send()
				}
				notify(refresh)
				continue
			}
			timer.Reset(500 * time.Millisecond)
		}
	}()
}
