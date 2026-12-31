//go:build !android

package main

import (
	"bufio"
	"context"
	"encoding/json"
	"io"
	"unicode/utf8"
)

const maxLine = 32 << 20

type message map[string]any

type request struct {
	ID, Of, Size                      int64
	Do, Body, URL, Agent, Proxy, Path string
	Via, BypassChina, Tun             bool
	On                                *bool
	Port                              int
	Timeout, Max, Parallel            int32
	Nodes                             json.RawMessage
	invalid                           bool
}

func readRequests(ctx context.Context, in io.Reader, dispatch func(request, int)) {
	scan := bufio.NewScanner(in)
	scan.Buffer(make([]byte, 64<<10), maxLine+1)
	for scan.Scan() && ctx.Err() == nil {
		b := scan.Bytes()
		var r request
		if len(b) > maxLine || !utf8.Valid(b) {
			return
		}
		if err := json.Unmarshal(b, &r); err != nil {
			if _, ok := err.(*json.UnmarshalTypeError); !ok || r.ID <= 0 {
				return
			}
			r.invalid = true
		}
		if r.ID <= 0 {
			return
		}
		dispatch(r, len(b))
	}
}

func writeMessages(ctx context.Context, out io.Writer, messages <-chan message) {
	for {
		select {
		case <-ctx.Done():
			return
		case m := <-messages:
			b, err := json.Marshal(m)
			if err != nil || len(b) > maxLine {
				return
			}
			b = append(b, '\n')
			if n, err := out.Write(b); err != nil || n != len(b) {
				return
			}
		}
	}
}
