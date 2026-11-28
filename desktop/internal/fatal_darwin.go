//go:build darwin

package internal

import "os/exec"

// 消息作为参数传给脚本，不拼进 AppleScript 字符串，就不用处理转义。
func ShowFatal(msg string) {
	_ = exec.Command("osascript",
		"-e", "on run argv",
		"-e", `display dialog (item 1 of argv) with title "Prism" buttons {"OK"} with icon stop default button 1`,
		"-e", "end run",
		msg,
	).Run()
}
