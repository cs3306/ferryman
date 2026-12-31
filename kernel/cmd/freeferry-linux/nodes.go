//go:build linux

package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"sort"
	"strconv"
	"strings"

	"freeferry/kernel"
)

// Field 是填空表单里的一格。Key 里的点表示层级，比如 ws-opts.path。
type Field struct {
	Key   string `json:"key"`
	Value string `json:"value"`
	Type  string `json:"type"` // string number bool list json
}

func parseProxy(proxy string) (map[string]any, error) {
	var m map[string]any
	if err := json.Unmarshal([]byte(proxy), &m); err != nil || m == nil {
		return nil, errors.New("节点内容不是有效的 JSON")
	}
	return m, nil
}

func flatten(m map[string]any) []Field {
	var out []Field
	var walk func(prefix string, m map[string]any)
	walk = func(prefix string, m map[string]any) {
		keys := make([]string, 0, len(m))
		for k := range m {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			key := prefix + k
			switch v := m[k].(type) {
			case map[string]any:
				walk(key+".", v)
			case string:
				out = append(out, Field{key, v, "string"})
			case float64:
				out = append(out, Field{key, strconv.FormatFloat(v, 'f', -1, 64), "number"})
			case bool:
				out = append(out, Field{key, strconv.FormatBool(v), "bool"})
			case []any:
				strs := make([]string, 0, len(v))
				for _, item := range v {
					s, ok := item.(string)
					if !ok {
						strs = nil
						break
					}
					strs = append(strs, s)
				}
				if strs != nil {
					out = append(out, Field{key, strings.Join(strs, ","), "list"})
				} else {
					b, _ := json.Marshal(v)
					out = append(out, Field{key, string(b), "json"})
				}
			case nil:
			default:
				b, _ := json.Marshal(v)
				out = append(out, Field{key, string(b), "json"})
			}
		}
	}
	walk("", m)
	return out
}

func lookup(m map[string]any, path []string) (any, bool) {
	var cur any = m
	for _, p := range path {
		mm, ok := cur.(map[string]any)
		if !ok {
			return nil, false
		}
		if cur, ok = mm[p]; !ok {
			return nil, false
		}
	}
	return cur, true
}

func assign(m map[string]any, path []string, v any) {
	for _, p := range path[:len(path)-1] {
		next, ok := m[p].(map[string]any)
		if !ok {
			next = map[string]any{}
			m[p] = next
		}
		m = next
	}
	m[path[len(path)-1]] = v
}

// 删掉一个键，并把因此变空的上层对象一起删掉。
func remove(m map[string]any, path []string) {
	if len(path) == 1 {
		delete(m, path[0])
		return
	}
	if sub, ok := m[path[0]].(map[string]any); ok {
		remove(sub, path[1:])
		if len(sub) == 0 {
			delete(m, path[0])
		}
	}
}

func splitList(s string) []any {
	out := []any{}
	for _, p := range strings.Split(s, ",") {
		if p = strings.TrimSpace(p); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// 一个文本值可能的几种类型，按可能性排序。原来有值就沿用原来的类型。
func candidates(key, text string, orig any, had bool) []any {
	if had {
		switch o := orig.(type) {
		case float64:
			if f, err := strconv.ParseFloat(text, 64); err == nil {
				return []any{f}
			}
			return nil
		case bool:
			if b, err := strconv.ParseBool(text); err == nil {
				return []any{b}
			}
			return nil
		case []any:
			var j []any
			if strings.HasPrefix(text, "[") && json.Unmarshal([]byte(text), &j) == nil {
				return []any{j}
			}
			return []any{splitList(text)}
		case map[string]any:
			return nil
		default:
			_ = o
			return []any{text}
		}
	}
	out := []any{text}
	if b, err := strconv.ParseBool(text); err == nil && (text == "true" || text == "false") {
		out = append(out, b)
	}
	if f, err := strconv.ParseFloat(text, 64); err == nil {
		out = append(out, f)
	}
	if strings.Contains(text, ",") || key == "alpn" {
		out = append(out, splitList(text))
	}
	return out
}

// applyFields 把表单里的修改套到节点上：set 里是改过或新填的格子，空值表示删掉这个字段。
// 改完用内核检查一遍，通不过就原样报错，不保存。type 字段不允许改。
func applyFields(proxy string, set map[string]string) (string, error) {
	m, err := parseProxy(proxy)
	if err != nil {
		return "", err
	}
	type change struct {
		path  []string
		cands []any
		pick  int
		clear bool
	}
	keys := make([]string, 0, len(set))
	for k := range set {
		if k == "type" || k == "" || strings.HasPrefix(k, ".") || strings.HasSuffix(k, ".") || strings.Contains(k, "..") {
			if k == "type" {
				continue
			}
			return "", fmt.Errorf("字段名 %q 不合法", k)
		}
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var changes []*change
	for _, k := range keys {
		path := strings.Split(k, ".")
		text := strings.TrimSpace(set[k])
		orig, had := lookup(m, path)
		c := &change{path: path}
		if text == "" {
			c.clear = true
		} else if c.cands = candidates(k, text, orig, had); len(c.cands) == 0 {
			return "", fmt.Errorf("字段 %s 的值 %q 格式不对", k, text)
		}
		changes = append(changes, c)
	}
	build := func() map[string]any {
		out, _ := parseProxy(proxy)
		for _, c := range changes {
			if c.clear {
				remove(out, c.path)
			} else {
				assign(out, c.path, c.cands[c.pick])
			}
		}
		return out
	}
	try := func() (string, bool) {
		b, err := json.Marshal(build())
		if err != nil {
			return "", false
		}
		return string(b), kernel.Check(string(b)) == nil
	}
	if s, ok := try(); ok {
		return s, nil
	}
	// 第一种类型不行，逐个字段换别的类型再试。
	for _, c := range changes {
		for i := 1; i < len(c.cands); i++ {
			c.pick = i
			if s, ok := try(); ok {
				return s, nil
			}
		}
		c.pick = 0
	}
	return "", errors.New("内核不接受改过的节点：请检查服务器、端口、必填项和取值")
}

func summary(n Node) (server string, port int) {
	m, err := parseProxy(n.Proxy)
	if err != nil {
		return "", 0
	}
	server, _ = m["server"].(string)
	if p, ok := m["port"].(float64); ok {
		port = int(p)
	}
	return
}

type rawSub struct {
	Nodes []struct {
		ID, Name, Protocol, Proxy string
	}
	Skipped int
}

// importNodes 把一份订阅内容并进节点列表：
// 没改过的节点按订阅更新；改过的节点保留你的修改；订阅里没有了的节点，没改过就删掉，改过就留着（变成手动节点）。
func importNodes(d *Data, subID, body string) (added, kept, skipped int, err error) {
	res, err := kernel.Read(body)
	if err != nil {
		return 0, 0, 0, errors.New("读不出节点：内容不是认识的订阅格式")
	}
	var r rawSub
	if err := json.Unmarshal([]byte(res), &r); err != nil {
		return 0, 0, 0, errors.New("内核返回了无法解析的结果")
	}
	existing := map[string]int{}
	for i, n := range d.Nodes {
		if n.Sub == subID && n.Origin != "" {
			existing[n.Origin] = i
		}
	}
	seen := map[string]bool{}
	var next []Node
	for _, n := range d.Nodes {
		if n.Sub != subID || n.Origin == "" {
			next = append(next, n)
		}
	}
	for _, rn := range r.Nodes {
		seen[rn.ID] = true
		if i, ok := existing[rn.ID]; ok && d.Nodes[i].Edited {
			next = append(next, d.Nodes[i])
			kept++
			continue
		}
		if i, ok := existing[rn.ID]; ok {
			n := d.Nodes[i]
			n.Name, n.Proxy, n.Orig = rn.Name, rn.Proxy, rn.Proxy
			next = append(next, n)
			continue
		}
		if subID == "" {
			// 粘贴导入的是手动节点：相同内容不重复添加，也不会因为下次粘贴而被删。
			id := shortID("paste", rn.ID)
			if slices.ContainsFunc(next, func(n Node) bool { return n.ID == id }) {
				continue
			}
			next = append(next, Node{ID: id, Name: rn.Name, Protocol: rn.Protocol, Proxy: rn.Proxy})
			added++
			continue
		}
		next = append(next, Node{ID: shortID(subID, rn.ID), Name: rn.Name, Protocol: rn.Protocol, Proxy: rn.Proxy, Sub: subID, Origin: rn.ID, Orig: rn.Proxy})
		added++
	}
	for origin, i := range existing {
		if !seen[origin] && d.Nodes[i].Edited {
			n := d.Nodes[i]
			n.Sub, n.Origin = "", ""
			next = append(next, n)
			kept++
		}
	}
	d.Nodes = next
	return added, kept, r.Skipped, nil
}

// manualNode 用表单填的字段新建一个节点（没有订阅也能用）。
func manualNode(protocol, name string, set map[string]string) (Node, error) {
	var known bool
	var list []kernel.Protocol
	_ = json.Unmarshal([]byte(kernel.Protocols()), &list)
	for _, p := range list {
		known = known || p.Type == protocol
	}
	if !known {
		return Node{}, fmt.Errorf("不认识的协议 %q", protocol)
	}
	base := `{"type":` + strconv.Quote(protocol) + `}`
	proxy, err := applyFields(base, set)
	if err != nil {
		return Node{}, err
	}
	if name = strings.TrimSpace(name); name == "" {
		name = protocol
	}
	return Node{ID: randomID(), Name: name, Protocol: protocolName(list, protocol), Proxy: proxy}, nil
}

func protocolName(list []kernel.Protocol, t string) string {
	i := slices.IndexFunc(list, func(p kernel.Protocol) bool { return p.Type == t })
	if i < 0 {
		return t
	}
	return list[i].Name
}
