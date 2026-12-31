// 探测与带宽计时改写自 AndroidLibXrayLite 的 libv2ray_utils（LGPL-3.0）。
package kernel

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/xtls/xray-core/transport/internet/reality"
)

func delay(parent context.Context, e *engine, tag, raw string, timeout int32) (ms int32, err error) {
	defer func() {
		if recover() != nil {
			ms = -1
			err = unreachable
		}
	}()
	if timeout <= 0 {
		return -1, invalid
	}
	if raw == "" {
		raw = "https://www.gstatic.com/generate_204"
	}
	ctx, cancel := context.WithTimeout(parent, time.Duration(timeout)*time.Millisecond)
	defer cancel()
	r := e.Outbound.GetHandler(tag).(*guarded).reality
	var nativeRejected atomic.Bool
	if r != nil {
		ctx = reality.WithProbe(ctx, &nativeRejected)
	}
	tr, closeTransport := transport(ctx, e, tag)
	defer closeTransport()
	client := http.Client{Transport: tr, CheckRedirect: redirect}
	best := int32(-1)
	for range 2 {
		req, err := request(ctx, raw, false)
		if err != nil {
			return -1, err
		}
		start := time.Now()
		res, err := client.Do(req)
		if err != nil {
			if r != nil && r.legacyOptions == nil && nativeRejected.Load() {
				break
			}
			continue
		}
		n, err := io.Copy(io.Discard, io.LimitReader(res.Body, maxBody+1))
		res.Body.Close()
		if err != nil || n > maxBody || res.StatusCode != 200 && res.StatusCode != 204 {
			continue
		}
		d := int32(time.Since(start).Milliseconds())
		if best < 0 || d < best {
			best = d
		}
	}
	denied := best < 0 && r != nil && r.refused(ctx, nativeRejected.Load())
	if parent.Err() != nil {
		return -1, canceled
	}
	if denied {
		return -2, nil
	}
	if best < 0 {
		return -1, unreachable
	}
	return best, nil
}

func (s *Session) Delay(url string, timeoutMillis int32) (int32, error) {
	r := s.probe()
	if r == nil {
		return -1, canceled
	}
	defer r.probes.Done()
	return delay(r.ctx, r.engine, "proxy", url, timeoutMillis)
}

type DelayListener interface{ Result(id string, millis int32) }
type ProgressListener interface {
	Progress(bytes, elapsedMillis int64)
}
type BandwidthListener interface {
	ProgressListener
	Traffic(down, up int64)
}

type Test struct {
	mu     sync.Mutex
	parent context.Context
	cancel context.CancelFunc
}

func NewTest() *Test { return &Test{} }
func (t *Test) Cancel() {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.cancel != nil {
		t.cancel()
	}
}
func (t *Test) begin() (context.Context, func()) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.cancel != nil {
		return nil, nil
	}
	parent := t.parent
	if parent == nil {
		parent = context.Background()
	}
	ctx, cancel := context.WithCancel(parent)
	t.cancel = cancel
	return ctx, func() {
		t.mu.Lock()
		defer t.mu.Unlock()
		cancel()
		t.cancel = nil
	}
}

type candidate struct {
	ID    string          `json:"id"`
	Proxy json.RawMessage `json:"proxy"`
}

func (e *engine) measure(ctx context.Context, i int, v candidate, raw string, timeout int32) (ms int32) {
	defer func() {
		if recover() != nil {
			ms = -1
		}
	}()
	tag := strconv.Itoa(i)
	if e.addProxy(tag, string(v.Proxy)) != nil {
		return -1
	}
	defer e.Outbound.RemoveHandler(e.Ctx, tag)
	ms, _ = delay(ctx, e, tag, raw, timeout)
	return ms
}

func (t *Test) Delays(nodes, url string, parallel, timeoutMillis int32, l DelayListener) (err error) {
	defer protect(&err)
	if l == nil || parallel < 1 || timeoutMillis <= 0 || len(nodes) > maxBody {
		return invalid
	}
	ctx, end := t.begin()
	if end == nil {
		return invalid
	}
	defer end()
	var rows []json.RawMessage
	if !boundedJSON(nodes, &rows) || len(rows) > maxNodes {
		return invalid
	}
	e := newEngine(ctx)
	defer e.Close()
	if e.Start() != nil {
		return invalid
	}
	workers := min(int(parallel), 32, len(rows))
	if strconv.IntSize == 32 {
		workers = min(workers, 8)
	}
	type result struct {
		id string
		ms int32
	}
	results := make(chan result, workers)
	var index atomic.Int32
	var wg sync.WaitGroup
	for range workers {
		wg.Go(func() {
			for ctx.Err() == nil {
				i := int(index.Add(1)) - 1
				if i >= len(rows) {
					return
				}
				var v candidate
				_ = json.Unmarshal(rows[i], &v)
				ms := e.measure(ctx, i, v, url, timeoutMillis)
				select {
				case results <- result{v.ID, ms}:
				case <-ctx.Done():
					return
				}
			}
		})
	}
	go func() { wg.Wait(); close(results) }()
	// 回调异常时也先让工作协程退出，再关闭实例。
	defer func() {
		if recover() != nil {
			t.Cancel()
			wg.Wait()
			err = invalid
		}
	}()
	for r := range results {
		if ctx.Err() == nil {
			l.Result(r.id, r.ms)
		}
	}
	return publicError(ctx, nil)
}

func (t *Test) Bandwidth(proxy, url string, maxMillis int32, l BandwidthListener) (err error) {
	defer protect(&err)
	if maxMillis <= 0 || l == nil {
		return invalid
	}
	ctx, end := t.begin()
	if end == nil {
		return invalid
	}
	defer end()
	e := newEngine(ctx)
	flush := func() {
		v := e.traffic()
		if v.Down != 0 || v.Up != 0 {
			l.Traffic(v.Down, v.Up)
		}
	}
	defer func() { e.Close(); flush() }()
	if e.addProxy("proxy", proxy) != nil || e.Start() != nil {
		return invalid
	}
	return bandwidth(ctx, e, url, time.Duration(maxMillis)*time.Millisecond, l, flush)
}

func bandwidth(parent context.Context, e *engine, url string, limit time.Duration, l BandwidthListener, flush func()) error {
	ctx, cancel := context.WithCancel(parent)
	defer cancel()
	var total atomic.Int64
	first := make(chan time.Time, 1)
	done := make(chan error, 1)
	go func() {
		done <- probeGET(ctx, e, url, func(r io.Reader) error {
			b := make([]byte, 32<<10)
			for {
				n, err := r.Read(b)
				if n > 0 && total.Add(int64(n)) == int64(n) {
					first <- time.Now()
				}
				if err == io.EOF {
					return nil
				}
				if err != nil {
					return unreachable
				}
			}
		})
	}()
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	timer := time.NewTimer(12 * time.Second)
	defer timer.Stop()
	var start time.Time
	report := func() {
		flush()
		if start.IsZero() {
			l.Progress(0, 0)
			return
		}
		l.Progress(total.Load(), min(time.Since(start), limit).Milliseconds())
	}
	for {
		select {
		case start = <-first:
			timer.Reset(limit - time.Since(start))
			tick.Reset(200 * time.Millisecond)
		case <-tick.C:
			report()
		case <-timer.C:
			cancel()
			<-done
			if parent.Err() != nil {
				return canceled
			}
			if start.IsZero() {
				return unreachable
			}
			report()
			return nil
		case err := <-done:
			if parent.Err() != nil {
				return canceled
			}
			if start.IsZero() {
				select {
				case start = <-first:
				default:
					if err == nil {
						return unreachable
					}
				}
			}
			report()
			return err
		}
	}
}
