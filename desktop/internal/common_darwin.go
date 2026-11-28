//go:build darwin

package internal

import (
	"os/exec"
	"strings"
)

func ShowFatal(msg string) {
	var b strings.Builder
	b.WriteByte('"')
	for _, r := range msg {
		switch r {
		case '\\', '"':
			b.WriteByte('\\')
			b.WriteRune(r)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		default:
			b.WriteRune(r)
		}
	}
	b.WriteByte('"')
	_ = exec.Command("osascript", "-e", "display dialog "+b.String()+` with title "Prism" buttons {"OK"} with icon stop default button 1`).Run()
}
