using System.Linq;
using Microsoft.UI.Xaml;
using Relay.App.Services;
using Relay.Core;

namespace Relay.App;

/// <summary>From a chosen phone to a tunnel: asking it, over the network or the cable, and following it when it moves.</summary>
public sealed partial class MainWindow
{
    /// <summary>Guards the two paths that can resolve a code at the same moment.</summary>
    private bool _connecting;

    /// <summary>Moves on when the person cancels, so what an abandoned attempt still brings back is dropped.</summary>
    private int _attempt;

    private void AbandonAttempt()
    {
        _attempt++;
        _connecting = false;
    }

    private void EndAttempt(int attempt)
    {
        if (attempt != _attempt) return;
        _connecting = false;
        // A page of Settings has buttons that waited for this.
        RefreshPage();
    }

    /// <summary>
    /// The last connection attempt, so "Try Again" can make it again.
    ///
    /// It used to be a label on a dismiss: every error whose button said
    /// Try Again just went back to the idle screen, the same as Dismiss
    /// beside it, so the one accented action promised something it did not
    /// do (docs/ux-audit.md P-01). Null when nothing has been attempted, in
    /// which case Try Again does what it always did.
    /// </summary>
    private Func<Task>? _lastAttempt;

    /// <summary>
    /// A phone appeared, moved or stopped sharing. Re-runs the same judgement
    /// the keystroke would have: someone who types two digits in under a second
    /// can easily beat the first beacon, and without this they are left looking
    /// at "still looking" while the phone sits in the list right below it.
    /// </summary>
    /// <summary>
    /// The code this session paired with, or null when we arrived by a route
    /// that has none — the eight-character code, or a QR.
    ///
    /// A code is drawn once per sharing session and kept for its life
    /// (/shared/pairing-beacon.md), so it is the only stable name the phone
    /// has across a change of address.
    /// </summary>
    private string? _pairedCode;

    /// <summary>The same for a phone that is being connected to, and has not answered yet.</summary>
    private string? _diallingCode;

    /// <summary>
    /// Re-points a live tunnel when the phone we paired with starts announcing
    /// itself from somewhere else.
    ///
    /// Matching on the code alone is safe here only because the tunnel is still
    /// up: sharing stopping kills it, so a phone that restarted sharing — and
    /// therefore drew a fresh code and fresh keys — cannot be what this is
    /// looking at. See /shared/pairing-beacon.md → "Following a phone that
    /// changes address".
    /// </summary>
    private void FollowIfMoved()
    {
        // A QR and the long code name no code of two digits. The phone that announces exactly the place
        // this session was given is the one it is with.
        if (_pairedCode is null && _diallingCode is null && _controller.StateName is ("Connected" or "Preparing") &&
            _controller.Payload is { } at && at.Transport != QrPayload.TransportAdb &&
            _discovery.Devices.FirstOrDefault(d => d.Host == at.Host && d.PortNumber == at.Port) is { } it)
        {
            if (_controller.StateName == "Connected") _pairedCode = it.Code; else _diallingCode = it.Code;
        }
        var code = _controller.StateName switch { "Connected" => _pairedCode, "Preparing" => _diallingCode, _ => null };
        if (code is null) return;

        var moved = _discovery.Devices.FirstOrDefault(d =>
            d.Code == code && d.Mode == QrPayload.ModeWireguard);
        if (moved is null) return;

        // RoamAsync is a no-op when the address has not actually changed, which
        // is every beacon but the one that matters.
        _ = _controller.RoamAsync(moved.Host, moved.PortNumber);
    }

    /// <summary>
    /// Hands a resolved phone to the controller. Guarded, because two paths can
    /// arrive here at once — the keystroke that completed the code and the
    /// beacon that arrived in the same moment — and connecting twice tears the
    /// first attempt down underneath itself.
    /// </summary>
    private async Task ConnectToAsync(LanDiscovery.Device device)
    {
        if (_connecting) return;

        // The beacon cannot carry keys — it is broadcast, and anything on the
        // network can read it — so a code alone is not a pairing. The phone
        // offers a port to ask on instead, and a phone that could not bind that
        // port says so by leaving it out. Then the QR is the only way in, and
        // saying that is better than "That's not a Relay code." in front of a
        // perfectly correct one, which reads as the two apps being incompatible.
        if (!device.CanPairByCode)
        {
            ShowLocalError("ERR_FULL_MODE_NEEDS_QR");
            return;
        }

        // The phone told us, on the one channel that survives a capture, that
        // its replies are not getting out. Without this the click spends twenty
        // seconds reaching ERR_WG_NO_HANDSHAKE — whose advice is "scan the QR
        // the phone is showing now", which is *wrong here* and sends someone to
        // re-scan a code that was never the problem.
        //
        // The cable does not use the network, so it is tried first.
        //
        // Said, not enforced: the beacon refreshes once a second, so a person
        // who turns the setting off and clicks again gets straight through, and
        // that retry is its own confirmation that the fix worked.
        _connecting = true;
        var attempt = _attempt;
        _localError = null;
        _lastAttempt = () => RetryPhoneAsync(device);
        try
        {
            if (device.RepliesBlocked)
            {
                await ConnectByCableAsync(device, "ERR_PHONE_REPLIES_BLOCKED");
                return;
            }

            var payload = await PairAsync(device.Host, device.PairingPort!.Value, device.Name);
            if (payload is null)
            {
                // PairAsync surfaced the reason. When it is silence from a phone that
                // still announces itself, something on the phone eats what this PC sends.
                if (attempt == _attempt && _localError == "ERR_HOST_UNREACHABLE" && _discovery.Devices.Any(d => d.Code == device.Code))
                    await ConnectByCableAsync(device, "ERR_PHONE_SEEN_NOT_REACHED");
                return;
            }
            _diallingCode = device.Code;
            try { await _controller.ConnectAsync(payload); }
            finally { _diallingCode = null; }

            // After, not before: connecting passes through states that are not
            // Connected, and OnStateChanged clears the code on every one of
            // them, so a code set up front would be gone by the time it was
            // wanted.
            if (_controller.StateName == "Connected") _pairedCode = device.Code;
        }
        finally
        {
            EndAttempt(attempt);
        }
    }

    /// <summary>
    /// The same phone again, found afresh by its code: by the time someone
    /// presses Try Again it may have moved to a new address, and the device
    /// remembered from the first attempt would dial the old one.
    /// </summary>
    private Task RetryPhoneAsync(LanDiscovery.Device previous)
    {
        var fresh = _discovery.MatchPhones(previous.Code);
        return ConnectToAsync(fresh.Count == 1 ? fresh[0] : previous);
    }

    private async void OnCodeConnectClick(object sender, RoutedEventArgs e)
    {
        if (!_longCode)
        {
            var digits = LanDiscovery.NormalizeCode(Digits.Latin(CodeBox.Text));
            if (digits is null)
            {
                ShowLocalError("ERR_CODE_INVALID");
                return;
            }
            var matches = _discovery.MatchPhones(digits);
            if (matches.Count != 1)
            {
                // Zero means the phone is not sharing or is on another network;
                // more than one needs a human to choose. Neither is a malformed
                // code, so neither says so.
                ShowLocalError(matches.Count == 0 ? "ERR_CODE_NOT_FOUND" : "ERR_CODE_AMBIGUOUS");
                return;
            }
            await ConnectToAsync(matches[0]);
            return;
        }

        var decoded = TypedCode.Decode(TypedCode.Normalize(Digits.Latin(CodeBox.Text)));
        if (decoded is null)
        {
            ShowLocalError("ERR_CODE_INVALID");
            return;
        }
        // The fallback code carries an address and port. Since ADR-0009 the
        // address is enough: ask there, and the keys come back over the exchange.
        // Not at the code's port, which is the tunnel's and answers no TCP.
        // The last character connects by itself, and Enter can follow it.
        if (_connecting) return;
        _connecting = true;
        var attempt = _attempt;
        _localError = null;
        _lastAttempt = () => ConnectByLongCodeAsync(decoded.Value);
        try
        {
            await _lastAttempt();
        }
        finally
        {
            EndAttempt(attempt);
        }
    }

    /// <summary>The network first and then the cable, like the two digits.</summary>
    private async Task ConnectByLongCodeAsync((string Host, int Port) code)
    {
        var attempt = _attempt;
        // Only a beacon can give it a name, and it often comes where none arrive.
        var announced = _discovery.Devices.FirstOrDefault(d => d.Host == code.Host);
        var payload = await PairAsync(code.Host, PairingDefaultPort, announced?.Name);
        if (payload is not null)
        {
            await _controller.ConnectAsync(payload);
        }
        else if (attempt == _attempt && _localError == "ERR_HOST_UNREACHABLE")
        {
            await ConnectByCableAsync(networkError: announced is null ? _localError : "ERR_PHONE_SEEN_NOT_REACHED", typedCode: code);
        }
    }

    private async void OnConnectAdbClick(object sender, RoutedEventArgs e)
    {
        if (_connecting) return;
        _connecting = true;
        var attempt = _attempt;
        _lastAttempt = () => ConnectByCableAsync();
        try
        {
            await ConnectByCableAsync();
        }
        finally
        {
            EndAttempt(attempt);
        }
    }

    /// <summary>
    /// Pairs and connects over the USB cable (ADR-0014).
    ///
    /// With a <paramref name="wanted"/> phone this is the way round a network that
    /// failed: only that phone will do, and if the cable is no help the error is
    /// <paramref name="networkError"/>, with what the cable needs under it.
    /// </summary>
    private async Task ConnectByCableAsync(
        LanDiscovery.Device? wanted = null, string? networkError = null, (string Host, int Port)? typedCode = null)
    {
        if (networkError is not null && typedCode is null && wanted is not { Name.Length: > 0 })
        {
            // Without a name or a code it cannot be told from another phone on the cable.
            ShowLocalError(networkError);
            return;
        }
        _localError = null;
        _busy = ("BusyCable", "BusyCableDetail");
        _mode = InputMode.Pairing;
        Render();

        var attempt = _attempt;
        var opened = await _controller.OpenCableAsync(wanted?.Name);
        if (attempt != _attempt)
        {
            if (opened.Link is { } late) await _controller.CloseCableAsync(late);
            return;
        }
        if (opened.Link is not { } link)
        {
            ShowLocalError(networkError ?? opened.ErrorCode!, networkError is null ? null : opened.ErrorCode);
            return;
        }
        var name = wanted?.Name ?? link.Model?.Replace('_', ' ');

        // The better use of a cable: once is enough, and then it can come out (ADR-0017).
        _busy = ("BusyHelper", "BusyHelperDetail");
        Render();
        var helped = await _controller.StartHelperAsync(link.Serial, wanted?.Host ?? typedCode?.Host);
        if (attempt != _attempt)
        {
            await _controller.CloseCableAsync(link);
            return;
        }
        // The phone's tunnel has moved to the helper's port since the code was read, and
        // the answer over the cable is held against the code.
        if (helped is { } now && typedCode is not null) typedCode = (now.Host, now.Port);
        if (helped is { Reachable: true } place)
        {
            var overNetwork = await PairAsync(place.Host, PairingDefaultPort, name);
            if (overNetwork is not null || attempt != _attempt || _localError == "ERR_PAIRING_DENIED")
            {
                await _controller.CloseCableAsync(link);
                if (overNetwork is null || attempt != _attempt) return;
                await _controller.ConnectAsync(overNetwork);
                // On the network, so a phone that moves is followed, as in ConnectToAsync.
                if (_controller.StateName == "Connected") _pairedCode = wanted?.Code;
                return;
            }
            _localError = null;
        }
        var payload = await PairAsync("127.0.0.1", link.PairingPort, name, forceTransport: QrPayload.TransportAdb, networkError, typedCode);
        if (payload is null)
        {
            await _controller.CloseCableAsync(link);
            return;
        }
        await _controller.ConnectAsync(payload);
    }

    /// <summary>Where a phone offers configurations (/shared/pairing-beacon.md).</summary>
    private const int PairingDefaultPort = 47655;

    /// <summary>
    /// Asks a phone for a configuration, and turns it into something dialable.
    ///
    /// This blocks on a person: the phone holds the request until someone taps
    /// Allow, for up to a minute. So the window says what it is waiting for
    /// rather than appearing to hang — "look at your phone" is the whole
    /// instruction, and a spinner alone would not give it.
    /// </summary>
    private async Task<QrPayload?> PairAsync(string host, int pairingPort, string? name, string? forceTransport = null,
        string? networkError = null, (string Host, int Port)? typedCode = null)
    {
        var attempt = _attempt;
        _busy = ("BusyPairing", "BusyPairingDetail");
        _mode = InputMode.Pairing;
        Render();

        LocalLog.Add($"Asking the phone at {host}:{pairingPort} for a connection");
        var asked = System.Diagnostics.Stopwatch.StartNew();

        // With this PC's identity, so the phone can offer "Always allow" and
        // recognise this computer next time (ADR-0012). Null if no key can be
        // kept, and then the request is exactly the one it always was.
        var result = await Task.Run(() =>
            new PairingClient(identity: DeviceIdentity.ForThisPc)
                .Fetch(host, pairingPort, Environment.MachineName));
        if (result.Ok && forceTransport == QrPayload.TransportAdb && typedCode is { } typed && !result.IsFrom(typed))
            result = PairingClient.Result.Fail("ERR_USB_OTHER_PHONE", "the typed code is not this phone's");

        LocalLog.Add(result.Ok
            ? $"The phone agreed after {asked.Elapsed.TotalSeconds:F1} s"
            : $"No connection from the phone after {asked.Elapsed.TotalSeconds:F1} s: {result.ErrorCode} ({result.Detail ?? "the phone's answer"})");

        // Cancelled while the phone was asking.
        if (attempt != _attempt) return null;

        // Both lines, not just the headline: leaving the pairing detail behind
        // put "Tap Allow on your phone" under "Setting up the connection", which
        // is an instruction for a prompt that has already been answered.
        _mode = InputMode.None;
        _busy = ("BusyConnecting", "BusyDetail");

        if (!result.Ok)
        {
            var code = result.ErrorCode ?? "ERR_HOST_UNREACHABLE";
            if (forceTransport == QrPayload.TransportAdb) code = code switch
            {
                // adb takes the connection itself, so a phone that does not serve the
                // cable shows up as a line that closes, not as one that does not open.
                "ERR_HOST_UNREACHABLE" => "ERR_USB_NOT_SHARING",
                "ERR_PAIRING_DENIED" => "ERR_USB_DENIED",
                _ => code,
            };
            ShowLocalError(networkError ?? code, networkError is null ? null : code);
            return null;
        }

        var resolvedHost = forceTransport == QrPayload.TransportAdb
            ? "127.0.0.1"
            : (result.Host ?? host);
        return new QrPayload
        {
            V = QrPayloadCodec.SupportedVersion,
            Mode = QrPayload.ModeWireguard,
            Host = resolvedHost,
            Port = result.Port,
            Name = name,
            Transport = forceTransport,
            Wg = result.Wg,
        };
    }
}
