namespace Relay.App;

/// <summary>The string keys an error code is told with: its name, its next step, and the action that most often fixes it.</summary>
internal static class ErrorWords
{
    public static (string Title, string Body, string? Primary) For(string code) => code switch
    {
        "ERR_QR_NEWER_VERSION" => ("ErrTitleCode", "ErrQrNewer", (string?)null),
        "ERR_QR_INVALID" => ("ErrTitleCode", "ErrQrInvalid", "ScanQr"),
        "ERR_CODE_INVALID" => ("ErrTitleCode", "ErrCodeInvalid", "EnterCode"),
        "ERR_CODE_NOT_FOUND" => ("ErrTitleCode", "ErrCodeNotFound", "EnterCode"),
        "ERR_CODE_AMBIGUOUS" => ("ErrTitleCode", "ErrCodeAmbiguous", "EnterCode"),
        "ERR_FULL_MODE_NEEDS_QR" => ("ErrTitleCode", "ErrFullModeNeedsQr", "ScanQr"),
        "ERR_HOST_UNREACHABLE" => ("ErrTitleNoPhone", "ErrHostUnreachable", "TryAgain"),
        "ERR_WRONG_NETWORK" => ("ErrTitleNetwork", "ErrWrongNetwork", "TryAgain"),
        "ERR_CONNECTION_LOST" => ("ErrTitleLost", "ErrConnectionLost", "TryAgain"),
        "ERR_PHONE_STOPPED" => ("ErrTitleStopped", "ErrPhoneStopped", "EnterCode"),
        "ERR_FIREWALL_BLOCKED" => ("ErrTitleBlocked", "ErrFirewall", "TryAgain"),
        "ERR_PROXY_APPLY_FAILED" => ("ErrTitleProxy", "ErrProxyApply", "TryAgain"),
        "ERR_ROLLBACK_INCOMPLETE" => ("ErrTitleRollback", "ErrRollback", "Disconnect"),
        "ERR_CAMERA_DENIED" => ("ErrTitleCamera", "ErrCameraDenied", "EnterCodeInstead"),
        // Full Mode (ADR-0008). A declined elevation prompt is its own
        // answer: "the tunnel failed" would send someone hunting their
        // network for something they chose two seconds earlier.
        "ERR_WG_ELEVATION_DECLINED" => ("ErrTitleElevation", "ErrWgElevationDeclined", "TryAgain"),
        "ERR_WG_START_FAILED" => ("ErrTitleTunnel", "ErrWgStartFailed", "TryAgain"),
        "ERR_WG_LEAK_PROTECTION" => ("ErrTitleTunnel", "ErrWgLeakProtection", "TryAgain"),
        "ERR_WG_ELEVATION_UNAVAILABLE" =>
            ("ErrTitleElevationBlocked", "ErrWgElevationUnavailable", (string?)null),
        "ERR_WG_NO_HANDSHAKE" => ("ErrTitleTunnel", "ErrWgNoHandshake", "ScanQr"),
        // The phone said so itself, on its broadcast, before anything was attempted.
        "ERR_PHONE_REPLIES_BLOCKED" =>
            ("ErrTitlePhoneBlocked", "ErrPhoneRepliesBlocked", "ErrVpnHelpKnown"),
        // Seen on the network and not reached there: the usual VPN case, which
        // "make sure you are on the same Wi-Fi" sent people the wrong way on.
        "ERR_PHONE_SEEN_NOT_REACHED" =>
            ("ErrTitlePhoneBlocked", "ErrPhoneSeenNotReached", "ErrVpnHelpKnown"),
        // The USB cable (ADR-0014).
        "ERR_USB_NO_ADB" => ("ErrTitleUsb", "ErrUsbNoAdb", "TryAgain"),
        "ERR_USB_NO_PHONE" => ("ErrTitleUsb", "ErrUsbNoPhone", "TryAgain"),
        "ERR_USB_UNAUTHORIZED" => ("ErrTitleUsb", "ErrUsbUnauthorized", "TryAgain"),
        "ERR_USB_MANY_PHONES" => ("ErrTitleUsb", "ErrUsbManyPhones", "TryAgain"),
        "ERR_USB_OTHER_PHONE" => ("ErrTitleUsb", "ErrUsbOtherPhone", "TryAgain"),
        "ERR_USB_FORWARD_FAILED" => ("ErrTitleUsb", "ErrUsbForwardFailed", "TryAgain"),
        "ERR_USB_NOT_SHARING" => ("ErrTitleUsb", "ErrUsbNotSharing", "TryAgain"),
        "ERR_USB_DENIED" => ("ErrTitlePairing", "ErrUsbDenied", "TryAgain"),
        "ERR_PAIRING_DENIED" => ("ErrTitlePairing", "ErrPairingDenied", "EnterCode"),
        "ERR_PAIRING_VERSION" => ("ErrTitlePairing", "ErrPairingVersion", "ScanQr"),
        "ERR_WG_ALREADY_RUNNING" => ("ErrTitleTunnel", "ErrWgAlreadyRunning", "Disconnect"),
        "ERR_WG_STOP_FAILED" => ("ErrTitleTunnel", "ErrWgStopFailed", "Disconnect"),
        "ERR_WG_LOCKDOWN_LEFT" => ("ErrTitleTunnel", "ErrWgLockdownLeft", "Disconnect"),
        // A code this build has no words for. It used to borrow the
        // retired proxy's message, which told people about a system setting
        // Relay no longer touches (P-02).
        _ => ("ErrTitleGeneric", "ErrGeneric", "TryAgain"),
    };

    /// <summary>
    /// The other thing worth trying. Where a VPN is the known reason its help comes first and a
    /// retry second; where it is one reason of several, its help is second.
    /// </summary>
    public static string? Second(string code) => code switch
    {
        "ERR_PHONE_REPLIES_BLOCKED" or "ERR_PHONE_SEEN_NOT_REACHED" => "TryAgain",
        "ERR_HOST_UNREACHABLE" or "ERR_CODE_NOT_FOUND" or "ERR_WG_NO_HANDSHAKE" => "ErrVpnHelp",
        _ => null,
    };
}
