package main

import (
	"net/netip"
	"path/filepath"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/windows/tunnel/winipcfg"
)

func currentRoutes() (routes, error) {
	table, err := winipcfg.GetIPForwardTable2(windows.AF_UNSPEC)
	if err != nil {
		return routes{}, err
	}
	ips, err := winipcfg.GetUnicastIPAddressTable(windows.AF_UNSPEC)
	if err != nil {
		return routes{}, err
	}
	addresses := make(map[int][]netip.Addr)
	for _, row := range ips {
		if !row.SkipAsSource && row.DadState == winipcfg.DadStatePreferred {
			i := int(row.InterfaceIndex)
			addresses[i] = append(addresses[i], row.Address.Addr())
		}
	}
	var defaults []winRoute
	for _, row := range table {
		if row.DestinationPrefix.Prefix().Bits() != 0 || row.Loopback || row.InterfaceIndex == 0 {
			continue
		}
		link, err := row.InterfaceLUID.IPInterface(winipcfg.AddressFamily(row.DestinationPrefix.RawPrefix.Family))
		if err != nil || !link.Connected || link.DisableDefaultRoutes {
			continue
		}
		defaults = append(defaults, winRoute{int(row.InterfaceIndex), row.NextHop.Addr(), uint64(row.Metric) + uint64(link.Metric)})
	}
	return bestRoutes(defaults, addresses), nil
}

func watchRoutes(changes chan<- struct{}) func() {
	r, _ := winipcfg.RegisterRouteChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibIPforwardRow2) { notify(changes) })
	a, _ := winipcfg.RegisterUnicastAddressChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibUnicastIPAddressRow) { notify(changes) })
	i, _ := winipcfg.RegisterInterfaceChangeCallback(func(winipcfg.MibNotificationType, *winipcfg.MibIPInterfaceRow) { notify(changes) })
	stop := watchPhonebooks(changes)
	return func() {
		stop()
		if i != nil {
			i.Unregister()
		}
		if a != nil {
			a.Unregister()
		}
		if r != nil {
			r.Unregister()
		}
	}
}

// 首次创建拨号连接前，拨号簿目录可能还不存在。逐级等子目录出现。
func phonebookWatch(root string) (windows.Handle, error) {
	dir := filepath.Join(root, "Microsoft", "Network", "Connections")
	h, err := windows.FindFirstChangeNotification(dir, true, windows.FILE_NOTIFY_CHANGE_FILE_NAME|windows.FILE_NOTIFY_CHANGE_LAST_WRITE)
	for dir != root && (err == windows.ERROR_PATH_NOT_FOUND || err == windows.ERROR_FILE_NOT_FOUND) {
		dir = filepath.Dir(dir)
		h, err = windows.FindFirstChangeNotification(dir, false, windows.FILE_NOTIFY_CHANGE_DIR_NAME)
	}
	return h, err
}

// 只新建拨号连接，未拨号时还没有网卡和路由通知。
func watchPhonebooks(changes chan<- struct{}) func() {
	stop, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return func() {}
	}
	handles := []windows.Handle{stop}
	roots := []string{""}
	for _, folder := range []*windows.KNOWNFOLDERID{windows.FOLDERID_RoamingAppData, windows.FOLDERID_ProgramData} {
		dir, err := windows.KnownFolderPath(folder, 0)
		if err != nil || !filepath.IsAbs(dir) {
			continue
		}
		dir = filepath.Clean(dir)
		if h, err := phonebookWatch(dir); err == nil {
			handles = append(handles, h)
			roots = append(roots, dir)
		}
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		for len(handles) > 1 {
			id, err := windows.WaitForMultipleObjects(handles, false, windows.INFINITE)
			if err != nil || id == 0 || id >= uint32(len(handles)) {
				return
			}
			h, err := phonebookWatch(roots[id])
			windows.FindCloseChangeNotification(handles[id])
			if err != nil {
				handles = append(handles[:id], handles[id+1:]...)
				roots = append(roots[:id], roots[id+1:]...)
			} else {
				handles[id] = h
			}
			notify(changes)
		}
	}()
	return func() {
		windows.SetEvent(stop)
		<-done
		for _, h := range handles[1:] {
			windows.FindCloseChangeNotification(h)
		}
		windows.CloseHandle(stop)
	}
}
