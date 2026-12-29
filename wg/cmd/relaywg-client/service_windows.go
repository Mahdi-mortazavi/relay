package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

// The tunnel as a Windows service, so that a person who chose it is asked for administrator
// permission once and not at every connection (docs/adr/0022-permission-once.md).
//
// Everything the service is told comes from a process that has no such permission. What may be
// asked of it is therefore decided here and in the service's own access list, never by the app.
const (
	installServiceFlag = "-install-service"
	removeServiceFlag  = "-remove-service"
	runServiceFlag     = "-service"

	// With removeServiceFlag, instead of an account: what an uninstall for all users asks for.
	everybody = "all"

	// First on the pipe when the service runs the tunnel: the same line the app would have
	// put on the command line. Must match ServiceTunnelHost.
	argumentsPrefix = "ARGUMENTS "

	servicePrefix = "RelayTunnel-"
	serviceFolder = "Relay Tunnel"

	stopPatience = 15 * time.Second
	askPatience  = 15 * time.Second
	maxArguments = 16 << 10
)

// tunnelFiles are what the copy needs. WinTun is loaded from beside the program.
var tunnelFiles = []string{"relaywg-client.exe", "wintun.dll"}

// The names [serviceName] makes, and no others.
var ourService = regexp.MustCompile(`\A` + servicePrefix + `[0-9a-f]{16}\z`)

// The pipe names the app makes (ElevatedTunnelHost.Start).
var pipeName = regexp.MustCompile(`\Arelay-wg-[0-9a-f]{32}\z`)

// runServiceCommand does what the first argument asks for when it is about the service. The
// flags of the tunnel itself are not among these.
func runServiceCommand(args []string) (handled bool, err error) {
	if len(args) != 2 {
		return false, nil
	}
	switch args[0] {
	case installServiceFlag:
		return true, installService(args[1])
	case removeServiceFlag:
		if args[1] == everybody {
			return true, removeServices()
		}
		return true, removeService(args[1])
	case runServiceFlag:
		owner, err := person(args[1])
		if err != nil {
			return true, err
		}
		return true, svc.Run(serviceName(args[1]), tunnelService{owner: owner})
	}
	return false, nil
}

// person is the account the service belongs to. A group would let everybody in it start this.
func person(sid string) (*windows.SID, error) {
	if !strings.HasPrefix(sid, "S-1-5-21-") && !strings.HasPrefix(sid, "S-1-12-1-") {
		return nil, fmt.Errorf("%q is not a person's account", sid)
	}
	parsed, err := windows.StringToSid(sid)
	if err != nil {
		return nil, fmt.Errorf("%q is not an account: %w", sid, err)
	}
	if parsed.String() != sid {
		return nil, fmt.Errorf("%q is not how Windows writes that account", sid)
	}
	_, _, kind, err := parsed.LookupAccount("")
	if err != nil {
		return nil, fmt.Errorf("nobody has the account %q: %w", sid, err)
	}
	if kind != windows.SidTypeUser {
		return nil, fmt.Errorf("%q is not a person's account", sid)
	}
	return parsed, nil
}

// serviceName must match ServiceTunnel.NameFor.
func serviceName(sid string) string {
	sum := sha256.Sum256([]byte(sid))
	return servicePrefix + hex.EncodeToString(sum[:8])
}

// serviceDirectory is asked of Windows: the environment of this process is the person's to set.
func serviceDirectory(sid string) (string, error) {
	programs, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, 0)
	if err != nil {
		return "", fmt.Errorf("finding Program Files: %w", err)
	}
	return filepath.Join(programs, serviceFolder, serviceName(sid)), nil
}

// Administrators and Windows change it, everybody may read and run it, and nothing is inherited.
const directoryAccess = "D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)"

// serviceAccess lets the person start it, stop it and ask how it is, and change nothing.
func serviceAccess(sid string) string {
	const all = "CCDCLCSWRPWPDTLOCRSDRCWDWO"
	return "D:(A;;" + all + ";;;SY)(A;;" + all + ";;;BA)(A;;CCLCRPWPLORC;;;" + sid + ")"
}

func installService(sid string) error {
	if _, err := person(sid); err != nil {
		return err
	}
	directory, err := serviceDirectory(sid)
	if err != nil {
		return err
	}
	manager, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("reaching the services: %w", err)
	}
	defer manager.Disconnect()

	name := serviceName(sid)
	service, err := manager.OpenService(name)
	if err == nil {
		defer service.Close()
		// It holds the files that are about to be replaced.
		if err := stopService(service); err != nil {
			return err
		}
	} else if !errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		return fmt.Errorf("opening the service: %w", err)
	}

	if err := copyTunnel(directory); err != nil {
		return err
	}
	program := filepath.Join(directory, tunnelFiles[0])
	if service != nil {
		// Relay for 32-bit Windows, before this one, keeps its copy in another Program Files.
		config, err := service.Config()
		if err != nil {
			return fmt.Errorf("asking what the service runs: %w", err)
		}
		if before := config.BinaryPathName; before != commandLine(program, sid) {
			config.BinaryPathName = commandLine(program, sid)
			if err := service.UpdateConfig(config); err != nil {
				return fmt.Errorf("saying what the service runs: %w", err)
			}
			if old := folderOf(before, name); old != "" && !strings.EqualFold(old, directory) {
				_ = removeFolder(old)
			}
		}
	}
	if service == nil {
		service, err = manager.CreateService(name, program, mgr.Config{
			ServiceType:  windows.SERVICE_WIN32_OWN_PROCESS,
			StartType:    mgr.StartManual,
			ErrorControl: mgr.ErrorNormal,
			DisplayName:  "Relay tunnel",
			Description:  "Makes Relay's network adapter for the person who chose \"Ask for permission only once\". Runs only while Relay is connected.",
		}, runServiceFlag, sid)
		if err != nil {
			return fmt.Errorf("creating the service: %w", err)
		}
		defer service.Close()
	}
	if err := protect(serviceAccess(sid), func(list *windows.ACL) error {
		return windows.SetSecurityInfo(service.Handle, windows.SE_SERVICE, windows.DACL_SECURITY_INFORMATION, nil, nil, list, nil)
	}); err != nil {
		return fmt.Errorf("saying who may start the service: %w", err)
	}
	fmt.Fprintf(os.Stderr, "%s is ready in %s\n", name, directory)
	return nil
}

// commandLine is what [mgr.Mgr.CreateService] makes of the same.
func commandLine(program, sid string) string {
	return windows.EscapeArg(program) + " " + runServiceFlag + " " + sid
}

// folderOf is where a service of ours has its copy, or nothing when that is not a folder
// this program could have made. Only an administrator can have written it.
func folderOf(command, name string) string {
	args, err := windows.DecomposeCommandLine(command)
	if err != nil || len(args) == 0 {
		return ""
	}
	folder := filepath.Dir(args[0])
	if !filepath.IsAbs(folder) || filepath.Base(folder) != name || filepath.Base(filepath.Dir(folder)) != serviceFolder {
		return ""
	}
	return folder
}

func protect(access string, apply func(*windows.ACL) error) error {
	descriptor, err := windows.SecurityDescriptorFromString(access)
	if err != nil {
		return err
	}
	list, _, err := descriptor.DACL()
	if err != nil {
		return err
	}
	return apply(list)
}

// copyTunnel puts this program and the driver beside it where only an administrator can
// change them. The access comes before the files, so there is no moment without it.
func copyTunnel(directory string) error {
	self, err := os.Executable()
	if err != nil {
		return err
	}
	for _, folder := range []string{filepath.Dir(directory), directory} {
		if err := os.Mkdir(folder, 0o755); err != nil && !errors.Is(err, os.ErrExist) {
			return fmt.Errorf("making %s: %w", folder, err)
		}
		if err := protect(directoryAccess, func(list *windows.ACL) error {
			return windows.SetNamedSecurityInfo(folder, windows.SE_FILE_OBJECT,
				windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION, nil, nil, list, nil)
		}); err != nil {
			return fmt.Errorf("protecting %s: %w", folder, err)
		}
	}
	for _, file := range tunnelFiles {
		from := filepath.Join(filepath.Dir(self), file)
		if file == tunnelFiles[0] {
			from = self
		}
		contents, err := os.ReadFile(from)
		if err != nil {
			return err
		}
		to := filepath.Join(directory, file)
		// Under another name first: a copy that was cut short must never be what runs.
		if err := os.WriteFile(to+".new", contents, 0o644); err != nil {
			return err
		}
		if err := os.Rename(to+".new", to); err != nil {
			return err
		}
	}
	return nil
}

func stopService(service *mgr.Service) error {
	if _, err := service.Control(svc.Stop); err != nil && !errors.Is(err, windows.ERROR_SERVICE_NOT_ACTIVE) &&
		!errors.Is(err, windows.ERROR_SERVICE_CANNOT_ACCEPT_CTRL) {
		return fmt.Errorf("stopping the service: %w", err)
	}
	for until := time.Now().Add(stopPatience); time.Now().Before(until); time.Sleep(100 * time.Millisecond) {
		status, err := service.Query()
		if err != nil {
			return fmt.Errorf("asking how the service is: %w", err)
		}
		if status.State == svc.Stopped {
			return nil
		}
	}
	return errors.New("the service would not stop")
}

func removeService(sid string) error {
	// Not [person]: an account that has been deleted since still has to be cleaned up after.
	if parsed, err := windows.StringToSid(sid); err != nil || parsed.String() != sid {
		return fmt.Errorf("%q is not an account", sid)
	}
	manager, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("reaching the services: %w", err)
	}
	defer manager.Disconnect()
	return removeNamed(manager, serviceName(sid))
}

// removeServices takes away what every account here left, for whoever takes Relay away from all of them.
func removeServices() error {
	manager, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("reaching the services: %w", err)
	}
	defer manager.Disconnect()
	names, err := manager.ListServices()
	if err != nil {
		return fmt.Errorf("listing the services: %w", err)
	}
	var failed []error
	for _, name := range names {
		if ourService.MatchString(name) {
			failed = append(failed, removeNamed(manager, name))
		}
	}
	return errors.Join(failed...)
}

func removeNamed(manager *mgr.Mgr, name string) error {
	programs, err := windows.KnownFolderPath(windows.FOLDERID_ProgramFiles, 0)
	if err != nil {
		return fmt.Errorf("finding Program Files: %w", err)
	}
	folders := []string{filepath.Join(programs, serviceFolder, name)}
	service, err := manager.OpenService(name)
	if err == nil {
		defer service.Close()
		if config, err := service.Config(); err == nil {
			if folder := folderOf(config.BinaryPathName, name); folder != "" && !strings.EqualFold(folder, folders[0]) {
				folders = append(folders, folder)
			}
		}
		if err := stopService(service); err != nil {
			return err
		}
		if err := service.Delete(); err != nil && !errors.Is(err, windows.ERROR_SERVICE_MARKED_FOR_DELETE) {
			return fmt.Errorf("removing the service: %w", err)
		}
	} else if !errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		return fmt.Errorf("opening the service: %w", err)
	}
	var failed []error
	for _, folder := range folders {
		failed = append(failed, removeFolder(folder))
	}
	return errors.Join(failed...)
}

func removeFolder(directory string) (err error) {
	// A process that has just ended can hold its file for a moment.
	for try := 0; ; try++ {
		if err = os.RemoveAll(directory); err == nil || try == 20 {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	_ = os.Remove(filepath.Dir(directory)) // Only when nobody else's is in it.
	return err
}

// tunnelService is one connection: it starts, runs the tunnel that the app at the other end
// of the pipe asks for, and ends with it.
type tunnelService struct {
	owner *windows.SID
}

func (s tunnelService) Execute(args []string, requests <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	status <- svc.Status{State: svc.StartPending}
	// The first is the service's own name. The rest is whatever the one who started it said.
	if len(args) != 2 || !pipeName.MatchString(args[1]) {
		return true, exitCleanFailure
	}
	channel, err := openChannel(args[1])
	if err != nil {
		return true, exitCleanFailure
	}
	defer channel.Close()
	app, err := s.belongsToOwner(channel)
	if err != nil {
		return true, exitCleanFailure
	}
	status <- svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptShutdown}

	ended := make(chan int, 1)
	go func() { ended <- serve(channel, app) }()
	for {
		select {
		case code := <-ended:
			return code != 0, uint32(code)
		case request := <-requests:
			switch request.Cmd {
			case svc.Interrogate:
				status <- request.CurrentStatus
			case svc.Stop, svc.Shutdown:
				status <- svc.Status{State: svc.StopPending, WaitHint: uint32(stopPatience.Milliseconds())}
				// As when the app goes away: the tunnel comes down, and a kill switch that is
				// meant to outlive a crash stays.
				channel.Close()
				select {
				case code := <-ended:
					return code != 0, uint32(code)
				case <-time.After(stopPatience):
					return true, exitCleanFailure
				}
			}
		}
	}
}

// belongsToOwner is that the app at the other end of the pipe is the person's own. Another
// account could make a pipe of the same name first, but it cannot start this service.
// It returns the app's program, which is not beside this one as it is without the service.
func (s tunnelService) belongsToOwner(channel io.ReadWriteCloser) (program string, err error) {
	pipe, ok := channel.(*os.File)
	if !ok {
		return "", errors.New("not a pipe")
	}
	raw, err := pipe.SyscallConn() // Fd() could take the handle out of its overlapped use.
	if err != nil {
		return "", err
	}
	var id uint32
	asked := raw.Control(func(handle uintptr) {
		err = windows.GetNamedPipeServerProcessId(windows.Handle(handle), &id)
	})
	if err := errors.Join(asked, err); err != nil {
		return "", fmt.Errorf("asking whose pipe it is: %w", err)
	}
	process, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, id)
	if err != nil {
		return "", fmt.Errorf("asking who the app is: %w", err)
	}
	defer windows.CloseHandle(process)
	var token windows.Token
	if err := windows.OpenProcessToken(process, windows.TOKEN_QUERY, &token); err != nil {
		return "", fmt.Errorf("asking who runs the app: %w", err)
	}
	defer token.Close()
	user, err := token.GetTokenUser()
	if err != nil {
		return "", err
	}
	if !user.User.Sid.Equals(s.owner) {
		return "", errors.New("the app is somebody else's")
	}
	path := make([]uint16, windows.MAX_LONG_PATH)
	size := uint32(len(path))
	if err := windows.QueryFullProcessImageName(process, 0, &path[0], &size); err != nil {
		return "", fmt.Errorf("asking which program the app is: %w", err)
	}
	return windows.UTF16ToString(path[:size]), nil
}

// serve reads what to do from the pipe and does it. app is the program at its other end, which
// listens for the phone while everything around the tunnel is closed.
func serve(channel io.ReadWriteCloser, app string) int {
	line, err := firstLine(channel)
	if err != nil {
		return exitCleanFailure
	}
	asked, ok := strings.CutPrefix(line, argumentsPrefix)
	if !ok {
		return exitCleanFailure
	}
	args, err := windows.DecomposeCommandLine("relay " + asked)
	if err != nil || len(args) == 0 {
		return exitCleanFailure
	}
	options, err := parseOptions(args[1:])
	if err != nil {
		return exitCleanFailure
	}
	if options.clearKillSwitch {
		if err := clearPersistentKillSwitch(); err != nil {
			return 1
		}
		return 0
	}
	// What the command line may say and a service may not be told.
	options.name = "Relay"
	options.discoveryApp = app
	options.pipe = "service"
	options.peerNearby = true
	return exitCodeOf(runOn(options, channel))
}

// firstLine takes no more than the line, because what follows it is the configuration.
func firstLine(channel io.Reader) (string, error) {
	timely, cancel := context.WithTimeout(context.Background(), askPatience)
	defer cancel()
	type answer struct {
		line string
		err  error
	}
	read := make(chan answer, 1)
	go func() {
		var line []byte
		one := make([]byte, 1)
		for len(line) < maxArguments {
			if _, err := io.ReadFull(channel, one); err != nil {
				read <- answer{err: err}
				return
			}
			if one[0] == '\n' {
				read <- answer{line: strings.TrimRight(string(line), "\r")}
				return
			}
			line = append(line, one[0])
		}
		read <- answer{err: bufio.ErrTooLong}
	}()
	select {
	case got := <-read:
		return got.line, got.err
	case <-timely.Done():
		return "", timely.Err()
	}
}

// carrierGrade is what some mobile hotspots hand out (RFC 6598).
var carrierGrade = netip.MustParsePrefix("100.64.0.0/10")

// nearby is whether an endpoint can be a phone beside this PC and not a server somewhere.
func nearby(endpoint string) bool {
	at, err := netip.ParseAddrPort(strings.TrimSpace(endpoint))
	if err != nil {
		return false
	}
	address := at.Addr().Unmap()
	return address.IsPrivate() || address.IsLoopback() || address.IsLinkLocalUnicast() || carrierGrade.Contains(address)
}

// peersNearby is the same for every peer in a configuration. One that does not say where it is
// would be found wherever it calls from.
func peersNearby(config string) error {
	placed := true
	for _, line := range strings.Split(config, "\n") {
		key, value, _ := strings.Cut(strings.TrimSpace(line), "=")
		switch key {
		case "public_key":
			if !placed {
				return errors.New("the phone has to have an address")
			}
			placed = false
		case "endpoint":
			if !nearby(value) {
				return errors.New("the phone has to be on a local network")
			}
			placed = true
		}
	}
	if !placed {
		return errors.New("the phone has to have an address")
	}
	return nil
}
