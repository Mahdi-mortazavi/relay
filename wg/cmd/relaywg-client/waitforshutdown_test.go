package main

import (
	"bufio"
	"io"
	"testing"
	"time"
)

// The parent writes DISCONNECT and closes the pipe immediately
// (WgTunnelSession.Stop). Both used to be separate channels in
// waitForShutdown, so select could see DISCONNECT and EOF at the same time
// and report a deliberate stop as a crash. That left the persistent WFP
// kill switch armed. Run the exact sequence repeatedly: the old code failed
// about half the time.
func TestDisconnectFollowedByPipeCloseIsIntentional(t *testing.T) {
	for i := 0; i < 100; i++ {
		reader, writer := io.Pipe()
		result := make(chan bool, 1)
		go func() {
			result <- waitForShutdown(bufio.NewReader(reader), false, make(chan struct{}), func(string) {})
		}()

		if _, err := io.WriteString(writer, disconnectCommand+"\n"); err != nil {
			t.Fatalf("attempt %d: write DISCONNECT: %v", i, err)
		}
		if err := writer.Close(); err != nil {
			t.Fatalf("attempt %d: close pipe: %v", i, err)
		}

		select {
		case intentional := <-result:
			if !intentional {
				t.Fatalf("attempt %d: DISCONNECT followed by EOF was treated as a crash", i)
			}
		case <-time.After(2 * time.Second):
			t.Fatalf("attempt %d: waitForShutdown did not return", i)
		}
		_ = reader.Close()
	}
}

func TestDisconnectIsIntentionalBeforeThePipeCloses(t *testing.T) {
	reader, writer := io.Pipe()
	defer reader.Close()
	defer writer.Close()

	result := make(chan bool, 1)
	go func() {
		result <- waitForShutdown(bufio.NewReader(reader), false, make(chan struct{}), func(string) {})
	}()

	if _, err := io.WriteString(writer, disconnectCommand+"\n"); err != nil {
		t.Fatalf("write DISCONNECT: %v", err)
	}

	select {
	case intentional := <-result:
		if !intentional {
			t.Fatal("DISCONNECT was treated as a crash")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("waitForShutdown did not return after DISCONNECT")
	}
}

func TestPipeCloseWithoutDisconnectIsACrash(t *testing.T) {
	reader, writer := io.Pipe()
	defer reader.Close()

	result := make(chan bool, 1)
	go func() {
		result <- waitForShutdown(bufio.NewReader(reader), false, make(chan struct{}), func(string) {})
	}()

	if err := writer.Close(); err != nil {
		t.Fatalf("close pipe: %v", err)
	}

	select {
	case intentional := <-result:
		if intentional {
			t.Fatal("an EOF without DISCONNECT was treated as an intentional stop")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("waitForShutdown did not return after EOF")
	}
}
