package main

import (
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	wininet        = windows.NewLazySystemDLL("wininet.dll")
	internetQuery  = wininet.NewProc("InternetQueryOptionW")
	internetSet    = wininet.NewProc("InternetSetOptionW")
	globalFree     = windows.NewLazySystemDLL("kernel32.dll").NewProc("GlobalFree")
	rasEnumEntries = windows.NewLazySystemDLL("rasapi32.dll").NewProc("RasEnumEntriesW")
)

type rasEntryName struct {
	size      uint32
	name      [257]uint16
	flags     uint32
	phonebook [261]uint16
}

func rasEntries() ([]string, error) {
	const size = uint32(unsafe.Sizeof(rasEntryName{}))
	entries := make([]rasEntryName, 1)
	for {
		entries[0].size = size
		n := uint32(len(entries)) * size
		var count uint32
		rc, _, _ := rasEnumEntries.Call(0, 0, uintptr(unsafe.Pointer(&entries[0])), uintptr(unsafe.Pointer(&n)), uintptr(unsafe.Pointer(&count)))
		const bufferTooSmall = 603
		if rc == bufferTooSmall && n > uint32(len(entries))*size && n <= maxLine {
			entries = make([]rasEntryName, (n+size-1)/size)
			continue
		}
		if rc != 0 || count > uint32(len(entries)) {
			return nil, errProxy
		}
		names := make([]string, count)
		for i := range names {
			names[i] = windows.UTF16ToString(entries[i].name[:])
		}
		return names, nil
	}
}

const (
	perConnection   = 75
	settingsChanged = 39
	refreshSettings = 37
	connFlags       = 1
	connServer      = 2
	connBypass      = 3
	connPAC         = 4
	connFlagsUI     = 10
)

// amd64 的 INTERNET_PER_CONN_OPTIONW 联合体占 8 字节。按实际类型保存指针，让 GC 能看到。
type stringOption struct {
	kind  uint32
	value *uint16
}

type connOptions struct {
	kind                uint32
	_                   uint32
	flags               uint32
	_                   uint32
	server, bypass, pac stringOption
}

type optionList struct {
	size          uint32
	connection    *uint16
	count, failed uint32
	options       *connOptions
}

func proxyOptions(name string, flags uint32) (*optionList, error) {
	list := &optionList{count: 4, options: &connOptions{kind: flags}}
	list.size = uint32(unsafe.Sizeof(*list))
	list.options.server.kind = connServer
	list.options.bypass.kind = connBypass
	list.options.pac.kind = connPAC
	if name != "" {
		var err error
		list.connection, err = windows.UTF16PtrFromString(name)
		if err != nil {
			return nil, errProxy
		}
	}
	return list, nil
}

func queryProxy(name string) (winSettings, error) {
	// FLAGS_UI 保留用户勾选的自动检测，不受最近一次探测成败影响。
	list, err := proxyOptions(name, connFlagsUI)
	if err != nil {
		return winSettings{}, err
	}
	size := list.size
	ok, _, _ := internetQuery.Call(0, perConnection, uintptr(unsafe.Pointer(list)), uintptr(unsafe.Pointer(&size)))
	o := list.options
	for _, p := range []*uint16{o.server.value, o.bypass.value, o.pac.value} {
		if p != nil {
			defer globalFree.Call(uintptr(unsafe.Pointer(p)))
		}
	}
	if ok == 0 {
		return winSettings{}, errProxy
	}
	return winSettings{
		Flags:  o.flags,
		Server: windows.UTF16PtrToString(o.server.value),
		Bypass: windows.UTF16PtrToString(o.bypass.value),
		PAC:    windows.UTF16PtrToString(o.pac.value),
	}, nil
}

func writeProxy(name string, s winSettings) error {
	list, err := proxyOptions(name, connFlags)
	if err != nil {
		return err
	}
	o := list.options
	o.flags = s.Flags
	for _, v := range []struct {
		option *stringOption
		text   string
	}{{&o.server, s.Server}, {&o.bypass, s.Bypass}, {&o.pac, s.PAC}} {
		v.option.value, err = windows.UTF16PtrFromString(v.text)
		if err != nil {
			return errProxy
		}
	}
	ok, _, _ := internetSet.Call(0, perConnection, uintptr(unsafe.Pointer(list)), uintptr(list.size))
	if ok == 0 {
		return errProxy
	}
	changed, _, _ := internetSet.Call(0, settingsChanged, 0, 0)
	refreshed, _, _ := internetSet.Call(0, refreshSettings, 0, 0)
	if changed == 0 || refreshed == 0 {
		return errProxy
	}
	return nil
}
