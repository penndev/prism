//go:build !darwin && !windows

package internal

import (
	"fmt"
	"os"
)

func ShowFatal(msg string) {
	fmt.Fprintln(os.Stderr, msg)
}
