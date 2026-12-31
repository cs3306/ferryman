package kernel

import (
	"encoding/json"
	"sort"
	"strings"
)

// Check 校验一个节点是否能被内核接受，参数是 Read 返回的节点 proxy 字段（JSON 文本）。
// 手动改过节点后，保存前先用它检查。出错时返回的错误不含节点内容。
func Check(proxy string) (err error) {
	defer protect(&err)
	var p fields
	if len(proxy) > maxNode || !boundedJSON(proxy, &p) || p == nil {
		return invalid
	}
	out, err := prepare(p)
	if err != nil {
		return err
	}
	if out.borrowed != nil {
		out.borrowed.Close()
	}
	return nil
}

// Protocol 是一种协议在填空表单里能出现的字段。
type Protocol struct {
	Type string   `json:"type"`
	Name string   `json:"name"`
	Keys []string `json:"keys"`
}

// Protocols 列出所有支持的协议，以及每种协议认识的字段名，供界面生成表单。
// 字段名与 Clash/mihomo 的写法一致；带层级的用“父.子”表示，比如 ws-opts.path。
func Protocols() string {
	var list []Protocol
	for kind, name := range protocols {
		keys := append([]string{"server", "port"}, strings.Fields(optionsByType[kind])...)
		sort.Strings(keys[2:])
		list = append(list, Protocol{kind, name, keys})
	}
	sort.Slice(list, func(i, j int) bool { return list[i].Type < list[j].Type })
	b, _ := json.Marshal(list)
	return string(b)
}
