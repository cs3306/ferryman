//go:build !android

package kernel

import "context"

// 请求可能在工作协程启动前就被取消。
func NewTestContext(ctx context.Context) *Test { return &Test{parent: ctx} }

func SaveContext(ctx context.Context, via *Session, url, path string, size int64, listener ProgressListener) (string, error) {
	return save(ctx, via, url, path, size, listener, saveIdle)
}

func FetchContext(ctx context.Context, via *Session, url, agent string) (*Download, error) {
	if via == nil {
		return download(ctx, nil, url, agent)
	}
	r, ctx, done := via.probeContext(ctx)
	if r == nil {
		return nil, canceled
	}
	defer done()
	return download(ctx, r.engine, url, agent)
}

func (s *Session) DelayContext(ctx context.Context, url string, timeout int32) (int32, error) {
	r, ctx, done := s.probeContext(ctx)
	if r == nil {
		return -1, canceled
	}
	defer done()
	return delay(ctx, r.engine, "proxy", url, timeout)
}

func (s *Session) GetContext(ctx context.Context, url string, maxBytes int32) (string, error) {
	if maxBytes <= 0 {
		return "", invalid
	}
	r, ctx, done := s.probeContext(ctx)
	if r == nil {
		return "", canceled
	}
	defer done()
	return r.get(ctx, url, maxBytes)
}
