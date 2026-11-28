//go:build windows

package internal

import "golang.org/x/sys/windows"

func ShowFatal(msg string) {
	text, err := windows.UTF16PtrFromString(msg)
	if err != nil {
		return
	}
	caption, err := windows.UTF16PtrFromString("Prism")
	if err != nil {
		return
	}
	_, _ = windows.MessageBox(0, text, caption, windows.MB_ICONERROR|windows.MB_OK)
}
