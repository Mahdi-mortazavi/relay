# Breaks the product in one named way. Only ever run on a CI runner, by a commit that is reverted.
import io, sys

CORE = 'windows/Relay.Core/WgTunnelSession.cs'
APP = 'windows/Relay.App/Services/AppController.cs'
CLIENT = 'wg/cmd/relaywg-client/main.go'

BREAKS = {
    # what 2.13.0 shipped
    'static-field': (APP, 'private static string TunnelExecutablePath =>\n        Path.Combine(AppContext.BaseDirectory, "relaywg-client.exe");',
                     'private static readonly string TunnelExecutablePath =\n        Path.Combine(AppContext.BaseDirectory, "relaywg-client.exe");'),
    'no-stats': (CLIENT, '	if cfg.emitStats {\n', '	if false {\n'),
    'no-dns': (CLIENT, '	if dns != "" {\n		server, err := netip.ParseAddr(dns)\n		if err != nil {\n			return fmt.Errorf("dns %q: %w", dns, err)',
               '	if dns == "none" {\n		server, err := netip.ParseAddr(dns)\n		if err != nil {\n			return fmt.Errorf("dns %q: %w", dns, err)'),
    'no-filters': (CORE, 'if (!blockLeaks) arguments.Add(DisableLeakBlockArgument);', 'arguments.Add(DisableLeakBlockArgument);'),
    'process-left': (CORE, '                tunnel.CloseInput();\n                if (!tunnel.WaitForExit(TimeSpan.FromSeconds(10)))',
                     '                return true;\n                if (!tunnel.WaitForExit(TimeSpan.FromSeconds(10)))'),
    'route-left': (APP, '        StopSupervisor();\n\n        // Full Mode first',
                   '        StopSupervisor();\n        System.Diagnostics.Process.Start("route", "add 192.0.2.0 mask 255.255.255.0 192.168.213.2")!.WaitForExit();\n\n        // Full Mode first'),
    'no-second': (CORE, 'public bool IsRunning => _tunnel is { HasExited: false };\n',
                  'private bool _once;\n    public bool IsRunning { get { var was = _once; _once = true; return was; } }\n'),
    'lan-open': (CORE, 'if (!clean.BlockLan) arguments.Add(AllowLanArgument);', 'arguments.Add(AllowLanArgument);'),
    'not-cleared': (CORE, '        try\n        {\n            var info = new ProcessStartInfo(executablePath, WgTunnelSession.ClearKillSwitchArgument)',
                    '        if (executablePath.Length > 0) return true;\n        try\n        {\n            var info = new ProcessStartInfo(executablePath, WgTunnelSession.ClearKillSwitchArgument)'),
    'old-backup': ('windows/Relay.Core/Proxy/ProxySnapshot.cs', 'ProxySnapshot Original, string AppliedServer)',
                   'ProxySnapshot Original, [property: System.Text.Json.Serialization.JsonPropertyName("applied")] string AppliedServer)'),
    'never-gone': (CLIENT, '		gone = peerLost(dev)\n', '		_ = peerLost\n'),
    'no-hold': (CORE, 'if (holdOnLoss) arguments.Add(HoldOnLossArgument);', ''),
}

BREAKS['no-second-after-failure'] = BREAKS['no-second']

BREAKS['old-stops-new'] = (APP, '            // attempt may be up by now, and stopping "the tunnel" would stop that one.\n',
                           '            // attempt may be up by now, and stopping "the tunnel" would stop that one.\n            try { await TunnelDisconnectLocked(); } catch { }\n')
BREAKS['flush'] = (CLIENT, '	if _, err := io.WriteString(channel, "READY\\n"); err != nil {',
                   '	windows.NewLazySystemDLL("dnsapi.dll").NewProc("DnsFlushResolverCache").Call()\n	if _, err := io.WriteString(channel, "READY\\n"); err != nil {')
BREAKS['baseline'] = BREAKS['no-ipv6'] = (CLIENT, 'package main', 'package main')

# The app kills a client that will not leave, so it takes both to leave one behind.
STAYS = (CLIENT, '			if !open {\n				return false\n			}\n			if line == disconnectCommand {\n				return true',
         '			if !open {\n				select {}\n			}\n			if line == disconnectCommand {\n				return true')

for path, old, new in [BREAKS[sys.argv[1]]] + ([STAYS] if sys.argv[1] == 'process-left' else []):
    s = io.open(path, encoding='utf-8', newline='').read().replace('\r\n', '\n')
    assert s.count(old) == 1, (path, s.count(old))
    io.open(path, 'w', encoding='utf-8', newline='').write(s.replace(old, new))
    print('broke', path, 'with', sys.argv[1])
