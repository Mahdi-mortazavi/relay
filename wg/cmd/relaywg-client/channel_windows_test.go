package main

import (
	"bufio"
	"fmt"
	"os"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/windows"
)

// The app listens for PEER-LOST and STATS while this process waits for a
// command. Both have to work at once, with the app saying nothing.
func TestALineReachesTheAppWhileTheClientWaitsForACommand(t *testing.T) {
	name := fmt.Sprintf("relay-test-%d", os.Getpid())
	path, err := windows.UTF16PtrFromString(`\\.\pipe\` + name)
	if err != nil {
		t.Fatal(err)
	}
	handle, err := windows.CreateNamedPipe(path,
		windows.PIPE_ACCESS_DUPLEX|windows.FILE_FLAG_OVERLAPPED,
		windows.PIPE_TYPE_BYTE|windows.PIPE_WAIT, 1, 4096, 4096, 0, nil)
	if err != nil {
		t.Fatalf("creating the pipe: %v", err)
	}
	app := os.NewFile(uintptr(handle), name)
	defer app.Close()

	channel, err := openChannel(name)
	if err != nil {
		t.Fatal(err)
	}
	defer channel.Close()

	go bufio.NewReader(channel).ReadString('\n') // the wait for a command
	time.Sleep(200 * time.Millisecond)

	go fmt.Fprintln(channel, peerLostLine)
	got := make(chan string, 1)
	go func() {
		line, _ := bufio.NewReader(app).ReadString('\n')
		got <- strings.TrimSpace(line)
	}()
	select {
	case line := <-got:
		if line != peerLostLine {
			t.Errorf("the app read %q, want %q", line, peerLostLine)
		}
	case <-time.After(3 * time.Second):
		t.Error("the line never reached the app: the pending read is holding it back")
		fmt.Fprintln(app, "unblock")
	}
}
