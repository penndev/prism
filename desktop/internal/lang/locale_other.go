//go:build !windows

package lang

import (
	"os"
	"os/exec"
	"os/user"
	"path/filepath"
	"runtime"
	"strings"
)

func osLanguageTag() string {
	if runtime.GOOS == "darwin" {
		// tun 用 sudo 拉起后进程是 root。defaults -g 读的是 root 的偏好，
		// 登录用户是中文时这里会空，最后掉成英文。改读控制台用户的 plist。
		cmd := exec.Command("defaults", "read", "-g", "AppleLanguages")
		if os.Geteuid() == 0 {
			out, err := exec.Command("stat", "-f", "%Su", "/dev/console").Output()
			name := strings.TrimSpace(string(out))
			if err == nil && name != "" && name != "root" {
				if u, err := user.Lookup(name); err == nil {
					plist := filepath.Join(u.HomeDir, "Library/Preferences/.GlobalPreferences.plist")
					cmd = exec.Command("defaults", "read", plist, "AppleLanguages")
				}
			}
		}
		out, err := cmd.Output()
		if err == nil {
			s := string(out)
			if i := strings.Index(s, `"`); i >= 0 {
				s = s[i+1:]
				if j := strings.Index(s, `"`); j >= 0 {
					return s[:j]
				}
			}
		}
	}
	for _, key := range []string{"LC_ALL", "LC_MESSAGES", "LANG"} {
		v := strings.TrimSpace(os.Getenv(key))
		if v != "" && v != "C" && v != "POSIX" {
			return v
		}
	}
	return ""
}
