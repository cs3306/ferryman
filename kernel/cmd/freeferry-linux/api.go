//go:build linux

package main

import (
	"crypto/subtle"
	"embed"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"net"
	"net/http"
	"net/url"

	"freeferry/kernel"
)

//go:embed web/*
var webFiles embed.FS

type App struct {
	store *Store
	eng   *Engine
	token string
	busy  chan struct{} // 同一时间只做一件耗时的事（拉订阅、测速）
}

func newApp(s *Store, e *Engine, token string) *App {
	return &App{store: s, eng: e, token: token, busy: make(chan struct{}, 1)}
}

type apiError struct {
	code int
	msg  string
}

func (e apiError) Error() string { return e.msg }

func fail(code int, msg string) error { return apiError{code, msg} }

func reply(w http.ResponseWriter, v any, err error) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	if err != nil {
		code := http.StatusBadRequest
		var ae apiError
		if errors.As(err, &ae) {
			code = ae.code
		}
		w.WriteHeader(code)
		json.NewEncoder(w).Encode(map[string]string{"error": err.Error()})
		return
	}
	json.NewEncoder(w).Encode(v)
}

func decode(r *http.Request, v any) error {
	b, err := io.ReadAll(io.LimitReader(r.Body, 12<<20))
	if err != nil {
		return err
	}
	if len(b) == 0 {
		return nil
	}
	if err := json.Unmarshal(b, v); err != nil {
		return fail(400, "请求内容不是有效的 JSON")
	}
	return nil
}

// 网页端（TCP）要令牌、Host 对得上、改动类请求带自定义头；CLI 走权限 0600 的 Unix socket，不用令牌。
func (a *App) guard(web bool, h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if web {
			host, _, err := net.SplitHostPort(r.Host)
			if err != nil || host != "127.0.0.1" && host != "localhost" && host != "[::1]" && host != "::1" {
				http.Error(w, "bad host", http.StatusForbidden)
				return
			}
			if t := r.URL.Query().Get("token"); r.Method == http.MethodGet && r.URL.Path == "/" && t != "" {
				if subtle.ConstantTimeCompare([]byte(t), []byte(a.token)) == 1 {
					http.SetCookie(w, &http.Cookie{Name: "ff", Value: a.token, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode})
					http.Redirect(w, r, "/", http.StatusSeeOther)
					return
				}
			}
			c, _ := r.Cookie("ff")
			if c == nil || subtle.ConstantTimeCompare([]byte(c.Value), []byte(a.token)) != 1 {
				http.Error(w, "需要令牌：运行 freeferry-linux open 打开网页，令牌存在 ~/.config/freeferry/token", http.StatusUnauthorized)
				return
			}
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			if r.Header.Get("X-FF") != "1" {
				http.Error(w, "missing header", http.StatusForbidden)
				return
			}
			if o := r.Header.Get("Origin"); web && o != "" {
				if u, err := url.Parse(o); err != nil || u.Host != r.Host {
					http.Error(w, "bad origin", http.StatusForbidden)
					return
				}
			}
		}
		h.ServeHTTP(w, r)
	})
}

func (a *App) handler() http.Handler {
	mux := http.NewServeMux()
	sub, _ := fs.Sub(webFiles, "web")
	mux.Handle("GET /", http.FileServerFS(sub))
	mux.HandleFunc("GET /favicon.ico", func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusNoContent) })
	mux.HandleFunc("GET /api/state", a.state)
	mux.HandleFunc("PUT /api/settings", a.putSettings)
	mux.HandleFunc("POST /api/start", a.start)
	mux.HandleFunc("POST /api/stop", a.stop)
	mux.HandleFunc("POST /api/subs", a.addSub)
	mux.HandleFunc("POST /api/subs/refresh", a.refreshSubs)
	mux.HandleFunc("DELETE /api/subs/{id}", a.delSub)
	mux.HandleFunc("POST /api/import", a.importText)
	mux.HandleFunc("GET /api/protocols", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, kernel.Protocols())
	})
	mux.HandleFunc("POST /api/nodes", a.newNode)
	mux.HandleFunc("GET /api/nodes/{id}", a.getNode)
	mux.HandleFunc("PUT /api/nodes/{id}", a.putNode)
	mux.HandleFunc("POST /api/nodes/{id}/reset", a.resetNode)
	mux.HandleFunc("DELETE /api/nodes/{id}", a.delNode)
	mux.HandleFunc("POST /api/delays", a.delays)
	return mux
}

func contains(s []string, v string) bool {
	for _, x := range s {
		if x == v {
			return true
		}
	}
	return false
}
