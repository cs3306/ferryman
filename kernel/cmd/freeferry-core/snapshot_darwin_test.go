package main

import (
	"os"
	"testing"
)

func TestMacSnapshotBytes(t *testing.T) {
	// 旧版在第一条 networksetup 命令执行前留下的记录。
	const off = `{"Enabled":false,"Server":"","Port":0}`
	const on = `{"Enabled":true,"Server":"127.0.0.1","Port":7890}`
	const tail = `,` + off + `,` + off + `],"Authenticated":false,"PAC":true,"URL":"https://example.test/pac","Bypass":null}`
	const before = `{"Manual":[` + off + tail
	const next = `{"Manual":[` + on + tail
	const saved = `{"网卡 A":{"Before":` + before + `,"Current":` + before + `,"Next":` + next + "}}\n"

	p := testProxy(t, &fakeSetup{}, t.TempDir())
	check(t, os.WriteFile(p.path(), []byte(saved), 0600))
	check(t, p.load())
	check(t, p.save())
	got, err := os.ReadFile(p.path())
	check(t, err)
	if string(got) != saved {
		t.Fatal("Mac 记录格式有变化")
	}
}
