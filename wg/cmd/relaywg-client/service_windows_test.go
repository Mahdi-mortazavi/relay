package main

import (
	"bufio"
	"bytes"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

func TestTheServiceBelongsToAPersonAndNotAGroup(t *testing.T) {
	for _, sid := range []string{
		"", "S-1-1-0", "S-1-5-32-545", "S-1-5-11", "S-1-5-18", "mahdi",
		"S-1-5-21-1-2-3-1001", // nobody here
		"S-1-5-21-1-2-3-1001)(A;;GA;;;WD",
	} {
		if _, err := person(sid); err == nil {
			t.Errorf("%q was taken for a person", sid)
		}
	}
	me := whoAmI(t)
	if _, err := person(me); err != nil {
		t.Errorf("the account running this is not a person: %v", err)
	}
	everyLocalUser := me[:strings.LastIndex(me, "-")] + "-513"
	if _, err := person(everyLocalUser); err == nil {
		t.Errorf("a group of this machine (%s) was taken for a person", everyLocalUser)
	}
}

func TestOnlyAPhoneOnALocalNetworkIsNearby(t *testing.T) {
	for endpoint, want := range map[string]bool{
		"192.168.43.1:51820": true, "10.0.0.2:1": true, "172.16.9.9:51820": true, "169.254.1.2:51820": true,
		"127.0.0.1:51821": true, "100.64.3.4:51820": true, "[fe80::1]:51820": true, "[fd00::1]:51820": true,
		"[::ffff:192.168.1.4]:51820": true,
		"8.8.8.8:51820":              false, "172.32.0.1:51820": false, "[2001:db8::1]:51820": false,
		"[::ffff:8.8.8.8]:51820": false, "example.com:51820": false, "": false,
	} {
		if got := nearby(endpoint); got != want {
			t.Errorf("nearby(%q) = %v", endpoint, got)
		}
	}
	if peersNearby("private_key=aa\npublic_key=bb\nendpoint=192.168.1.4:51820\npublic_key=cc\nendpoint=8.8.8.8:1\n") == nil {
		t.Error("a second peer far away was let in")
	}
	if err := peersNearby("private_key=aa\npublic_key=bb\nendpoint=192.168.1.4:51820\nallowed_ip=0.0.0.0/0\n"); err != nil {
		t.Errorf("a phone on the local network: %v", err)
	}
	for _, config := range []string{
		"private_key=aa\npublic_key=bb\nallowed_ip=0.0.0.0/0\n",
		"private_key=aa\npublic_key=bb\npublic_key=cc\nendpoint=192.168.1.4:51820\n",
	} {
		if peersNearby(config) == nil {
			t.Errorf("a peer that does not say where it is was let in: %q", config)
		}
	}
}

func TestOnlyAFolderOfOursIsTakenAway(t *testing.T) {
	const name = "RelayTunnel-0123456789abcdef"
	for command, want := range map[string]string{
		`"C:\Program Files (x86)\Relay Tunnel\` + name + `\relaywg-client.exe" -service S-1-5-21-1-2-3-1001`: `C:\Program Files (x86)\Relay Tunnel\` + name,
		`"C:\Windows\System32\svchost.exe" -k x`: "",
		`"C:\Relay Tunnel\other\a.exe"`:          "",
		`"Relay Tunnel\` + name + `\a.exe"`:      "",
		"":                                       "",
	} {
		if got := folderOf(command, name); got != want {
			t.Errorf("folderOf(%s) = %q", command, got)
		}
	}
}

func TestTheFirstLineTakesNothingOfWhatFollows(t *testing.T) {
	pipe := bytes.NewBufferString("ARGUMENTS -name Relay\r\nprivate_key=aa\n")
	line, err := firstLine(pipe)
	if err != nil || line != "ARGUMENTS -name Relay" {
		t.Fatalf("%q, %v", line, err)
	}
	if rest := pipe.String(); rest != "private_key=aa\n" {
		t.Errorf("what is left is %q", rest)
	}
	if _, err := firstLine(strings.NewReader(strings.Repeat("a", maxArguments+1))); !errors.Is(err, bufio.ErrTooLong) {
		t.Errorf("a line without an end: %v", err)
	}
}

// The whole life of the service on a real Windows, with the program as it ships.
func TestTheServiceIsInstalledForOnePersonAndRemoved(t *testing.T) {
	client := clientForService(t)
	me := whoAmI(t)
	directory, err := serviceDirectory(me)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { exec.Command(client, removeServiceFlag, me).Run() })
	for turn := 1; turn <= 2; turn++ { // The second is an update.
		if out, err := exec.Command(client, installServiceFlag, me).CombinedOutput(); err != nil {
			t.Fatalf("install %d: %v\n%s", turn, err, out)
		}
	}

	// What runs is a copy, and only an administrator can change it.
	for _, path := range []string{filepath.Dir(directory), directory, filepath.Join(directory, "relaywg-client.exe"), filepath.Join(directory, "wintun.dll")} {
		descriptor, err := windows.GetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, windows.DACL_SECURITY_INFORMATION)
		if err != nil {
			t.Fatalf("%s: %v", path, err)
		}
		access := descriptor.String()
		t.Logf("%s: %s", path, access)
		for _, entry := range strings.Split(access, "(")[1:] {
			fields := strings.Split(strings.TrimSuffix(entry, ")"), ";")
			who, rights := fields[5], fields[2]
			if who != "SY" && who != "BA" && rights != "0x1200a9" {
				t.Errorf("%s: %s may do %s", path, who, rights)
			}
		}
	}
	if left, _ := filepath.Glob(filepath.Join(directory, "*.new")); len(left) > 0 {
		t.Errorf("left behind: %v", left)
	}

	manager, err := mgr.Connect()
	if err != nil {
		t.Fatal(err)
	}
	defer manager.Disconnect()
	service, err := manager.OpenService(serviceName(me))
	if err != nil {
		t.Fatal(err)
	}
	defer service.Close()
	config, err := service.Config()
	if err != nil {
		t.Fatal(err)
	}
	// What another kind of Relay left: the service runs a copy somewhere else.
	elsewhere := filepath.Join(t.TempDir(), serviceFolder, serviceName(me))
	if err := os.MkdirAll(elsewhere, 0o755); err != nil {
		t.Fatal(err)
	}
	config.BinaryPathName = commandLine(filepath.Join(elsewhere, "relaywg-client.exe"), me)
	if err := service.UpdateConfig(config); err != nil {
		t.Fatal(err)
	}
	if out, err := exec.Command(client, installServiceFlag, me).CombinedOutput(); err != nil {
		t.Fatalf("install over another copy: %v\n%s", err, out)
	}
	if _, err := os.Stat(elsewhere); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("the copy that is not used any more is still there: %v", err)
	}
	if config, err = service.Config(); err != nil {
		t.Fatal(err)
	}
	// Unquoted, Windows would try C:\Program.exe first.
	if want := fmt.Sprintf(`"%s" -service %s`, filepath.Join(directory, "relaywg-client.exe"), me); config.BinaryPathName != want {
		t.Errorf("the service runs %s, not %s", config.BinaryPathName, want)
	}
	if config.StartType != mgr.StartManual {
		t.Errorf("the service starts by itself: %d", config.StartType)
	}
	descriptor, err := windows.GetSecurityInfo(service.Handle, windows.SE_SERVICE, windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		t.Fatal(err)
	}
	access := descriptor.String()
	t.Log(access)
	for _, entry := range strings.Split(access, "(")[1:] {
		fields := strings.Split(strings.TrimSuffix(entry, ")"), ";")
		who := fields[5]
		if who == "SY" || who == "BA" {
			continue
		}
		// Windows writes some accounts by two letters, and reads them too.
		account, err := windows.StringToSid(who)
		if err != nil || account.String() != me || fields[2] != "CCLCRPWPLORC" {
			t.Errorf("%s may do %s to the service", who, fields[2])
		}
	}

	// It is told nothing on its command line that it would act on.
	for _, args := range [][]string{nil, {"-clear-killswitch"}, {"relay-wg-" + strings.Repeat("0", 32)}, {`..\somewhere`}} {
		if err := service.Start(args...); err != nil {
			t.Logf("start %q: %v", args, err)
		}
		status := stoppedStatus(t, service)
		if status.ServiceSpecificExitCode != exitCleanFailure {
			t.Errorf("%q ended with %d", args, status.ServiceSpecificExitCode)
		}
	}

	if out, err := exec.Command(client, removeServiceFlag, me).CombinedOutput(); err != nil {
		t.Fatalf("remove: %v\n%s", err, out)
	}
	if _, err := os.Stat(directory); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("%s is still there: %v", directory, err)
	}
	if out, err := exec.Command(client, removeServiceFlag, me).CombinedOutput(); err != nil {
		t.Errorf("removing what is gone: %v\n%s", err, out)
	}

	// Taken away for everybody, by somebody who may be another account.
	service.Close()
	if out, err := exec.Command(client, installServiceFlag, me).CombinedOutput(); err != nil {
		t.Fatalf("install once more: %v\n%s", err, out)
	}
	if out, err := exec.Command(client, removeServiceFlag, everybody).CombinedOutput(); err != nil {
		t.Fatalf("remove for everybody: %v\n%s", err, out)
	}
	if left, err := manager.OpenService(serviceName(me)); err == nil {
		left.Close()
		t.Error("the service is still there")
	}
	if _, err := os.Stat(directory); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("%s is still there: %v", directory, err)
	}
}

func stoppedStatus(t *testing.T, service *mgr.Service) svc.Status {
	t.Helper()
	for until := time.Now().Add(20 * time.Second); time.Now().Before(until); time.Sleep(50 * time.Millisecond) {
		status, err := service.Query()
		if err != nil {
			t.Fatal(err)
		}
		if status.State == svc.Stopped {
			return status
		}
	}
	t.Fatal("the service did not end")
	return svc.Status{}
}

func clientForService(t *testing.T) string {
	t.Helper()
	client := os.Getenv("RELAYWG_CLIENT")
	if client == "" {
		t.Skip("RELAYWG_CLIENT is not set")
	}
	return client
}

func whoAmI(t *testing.T) string {
	t.Helper()
	user, err := windows.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		t.Fatal(err)
	}
	return user.User.Sid.String()
}
