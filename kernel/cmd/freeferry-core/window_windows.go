package main

import (
	"runtime"
	"sync/atomic"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	user32          = windows.NewLazySystemDLL("user32.dll")
	registerClass   = user32.NewProc("RegisterClassW")
	unregisterClass = user32.NewProc("UnregisterClassW")
	createWindow    = user32.NewProc("CreateWindowExW")
	destroyWindow   = user32.NewProc("DestroyWindow")
	defWindowProc   = user32.NewProc("DefWindowProcW")
	getMessage      = user32.NewProc("GetMessageW")
	dispatchMessage = user32.NewProc("DispatchMessageW")
	postMessage     = user32.NewProc("PostMessageW")
	watchPower      = user32.NewProc("RegisterSuspendResumeNotification")
	unwatchPower    = user32.NewProc("UnregisterSuspendResumeNotification")
)

const (
	wmClose           = 0x0010
	wmQueryEndSession = 0x0011
	wmEndSession      = 0x0016
	wmSettingChange   = 0x001a
	wmPowerBroadcast  = 0x0218
	resumeAutomatic   = 0x0012
)

type windowClass struct {
	style                              uint32
	proc                               uintptr
	classExtra, windowExtra            int32
	instance, icon, cursor, background windows.Handle
	menu, name                         *uint16
}

type windowMessage struct {
	hwnd           uintptr
	id             uint32
	wParam, lParam uintptr
	time           uint32
	x, y           int32
	private        uint32
}

type sessionWindow struct {
	hwnd    uintptr
	done    chan struct{}
	closing atomic.Bool
}

func startWindow(end func(), wake, changes chan<- struct{}) *sessionWindow {
	ready := make(chan uintptr)
	w := &sessionWindow{done: make(chan struct{})}
	go func() {
		defer close(w.done)
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()
		defer close(ready)
		proc := func(hwnd, id, wp, lp uintptr) uintptr {
			switch id {
			case wmClose:
				// 只有消息循环退出时才能销毁，避免提前失去注销通知。
				return 0
			case wmQueryEndSession:
				return 1
			case wmEndSession:
				if wp != 0 {
					end()
				}
				return 0
			case wmPowerBroadcast:
				if wp == resumeAutomatic {
					notify(wake)
				}
				return 1
			case wmSettingChange:
				notify(changes)
				return 0
			}
			result, _, _ := defWindowProc.Call(hwnd, id, wp, lp)
			return result
		}
		name, _ := windows.UTF16PtrFromString("FreeFerryCore")
		class := windowClass{proc: windows.NewCallback(proc), name: name}
		if windows.GetModuleHandleEx(windows.GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, nil, &class.instance) != nil {
			return
		}
		atom, _, _ := registerClass.Call(uintptr(unsafe.Pointer(&class)))
		if uint16(atom) == 0 {
			return
		}
		defer unregisterClass.Call(uintptr(unsafe.Pointer(name)), uintptr(class.instance))
		// 父窗口为零且不设 WS_VISIBLE。消息专用窗口收不到系统广播。
		hwnd, _, _ := createWindow.Call(0, uintptr(unsafe.Pointer(name)), 0, 0, 0, 0, 0, 0, 0, 0, uintptr(class.instance), 0)
		if hwnd == 0 {
			return
		}
		defer destroyWindow.Call(hwnd)
		// 待机时还联网的笔记本（Modern Standby），不登记就收不到睡眠和醒来的消息。0 表示发给窗口。
		if power, _, _ := watchPower.Call(hwnd, 0); power != 0 {
			defer unwatchPower.Call(power)
		}
		ready <- hwnd
		var msg windowMessage
		for !w.closing.Load() {
			result, _, _ := getMessage.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
			if int32(result) <= 0 {
				return
			}
			dispatchMessage.Call(uintptr(unsafe.Pointer(&msg)))
		}
	}()
	w.hwnd = <-ready
	if w.hwnd == 0 {
		return nil
	}
	return w
}

func (w *sessionWindow) close() {
	w.closing.Store(true)
	postMessage.Call(w.hwnd, 0, 0, 0)
	<-w.done
}
