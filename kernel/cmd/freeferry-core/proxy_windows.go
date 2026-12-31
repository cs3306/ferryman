package main

import (
	"errors"
	"os"
	"path/filepath"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

func localProxy() *winProxy {
	exe, _ := os.Executable()
	p := &winProxy{cmd: winSystem{rasEntries, queryProxy, writeProxy}, runOnce: recoveryEntry(exe, updateRunOnce)}
	if home, err := windows.KnownFolderPath(windows.FOLDERID_LocalAppData, 0); err == nil && filepath.IsAbs(home) {
		p.dir = filepath.Join(home, "FreeFerry")
	}
	return p
}

const runOnceKey = `Software\Microsoft\Windows\CurrentVersion\RunOnce`

func updateRunOnce(command string) error {
	if command != "" {
		key, _, err := registry.CreateKey(registry.CURRENT_USER, runOnceKey, registry.SET_VALUE)
		if err != nil {
			return err
		}
		defer key.Close()
		return key.SetStringValue("FreeFerry", command)
	}
	key, err := registry.OpenKey(registry.CURRENT_USER, runOnceKey, registry.SET_VALUE)
	if err == nil {
		defer key.Close()
		err = key.DeleteValue("FreeFerry")
	}
	if errors.Is(err, registry.ErrNotExist) {
		return nil
	}
	return err
}

func openSnapshot(path string) (*os.File, error) {
	return proxyFile(path, windows.GENERIC_READ, windows.OPEN_EXISTING)
}

func lockProxy(path string) (*os.File, error) {
	return proxyFile(path, windows.GENERIC_READ|windows.GENERIC_WRITE, windows.OPEN_ALWAYS)
}

func proxyFile(path string, access, disposition uint32) (*os.File, error) {
	dir, err := windows.UTF16PtrFromString(filepath.Dir(path))
	if err != nil {
		return nil, err
	}
	if attrs, err := windows.GetFileAttributes(dir); err != nil || attrs&windows.FILE_ATTRIBUTE_REPARSE_POINT != 0 {
		return nil, errProxy
	}
	name, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return nil, err
	}
	// 共享模式为零，锁文件随句柄关闭而解锁。按打开的句柄检查，拒绝重解析点。
	h, err := windows.CreateFile(name, access, 0, nil, disposition, windows.FILE_FLAG_OPEN_REPARSE_POINT, 0)
	if err != nil {
		return nil, err
	}
	var info windows.ByHandleFileInformation
	if kind, err := windows.GetFileType(h); err != nil || kind != windows.FILE_TYPE_DISK ||
		windows.GetFileInformationByHandle(h, &info) != nil ||
		info.FileAttributes&(windows.FILE_ATTRIBUTE_REPARSE_POINT|windows.FILE_ATTRIBUTE_DIRECTORY) != 0 || info.NumberOfLinks != 1 {
		windows.CloseHandle(h)
		return nil, errProxy
	}
	return os.NewFile(uintptr(h), path), nil
}
