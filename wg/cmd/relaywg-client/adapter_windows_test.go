package main

import (
	"errors"
	"fmt"
	"testing"

	"golang.org/x/sys/windows"
	"golang.zx2c4.com/wireguard/tun"
)

func TestAnAdapterThatIsSlowToComeUpIsTriedOnceMore(t *testing.T) {
	slow := errors.New("timed out waiting for device query")
	refused := fmt.Errorf("creating: %w", windows.ERROR_ACCESS_DENIED)
	for _, c := range []struct {
		name  string
		fails []error
		tries int
		want  error
	}{
		{"it comes up", []error{nil}, 1, nil},
		{"it comes up the second time", []error{slow, nil}, 2, nil},
		{"it never comes up", []error{slow, slow, nil}, 2, slow},
		{"not an administrator", []error{refused, nil}, 1, windows.ERROR_ACCESS_DENIED},
	} {
		t.Run(c.name, func(t *testing.T) {
			tries := 0
			_, err := createAdapter(func() (tun.Device, error) {
				tries++
				return nil, c.fails[tries-1]
			})
			if tries != c.tries || !errors.Is(err, c.want) {
				t.Fatalf("%d tries and %v, want %d and %v", tries, err, c.tries, c.want)
			}
		})
	}
}
