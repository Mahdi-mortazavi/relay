#!/usr/bin/env bash
# Relay's own helper, started on the phone itself (ADR-0018): no PC, no cable, no Shizuku.
#
# The finger is phone-ui.py's: Relay's own button, Android's real Settings, its real
# pairing screen, and the code typed in Relay's notification. The helper that comes of it
# then has to get a PC through a full-tunnel VPN and through lockdown, and the phone is
# really restarted once.
#
# Usage: phone-start-e2e.sh <output-directory>   (after both APKs are installed)
set -uo pipefail

OUT="${1:?usage: phone-start-e2e.sh <output-directory>}"
LOG=phone-start-e2e.log
HERE="$(dirname "$0")"
. "${HERE}/vpn-lab.sh"

STARTER='[r]elay-helper-starter'
CODE_SCREEN='Pair device with pairing code'
build_the_pc

ui() { python3 "${HERE}/phone-ui.py" "$OUT" "$@"; }
# A step the rest cannot do without.
need() { ui "$@" || { fail "the phone never showed '$2'"; finish; }; }
starter() { adb shell "pgrep -f '$STARTER'" | tr -d '\r' | head -1; }
starter_comes() {
  for _ in $(seq 1 "$1"); do [ -n "$(starter)" ] && return; sleep 1; done
  fail "$2"; finish
}
finish() {
  adb exec-out screencap -p > "${OUT}/last-screen.png"
  adb logcat -d -s RelayLocalAdb RelayLanHelper RelayOwnHelper RelayLanSession Relay adbd NsdService AdbDebuggingManager > "${OUT}/phone-start-logcat.txt" 2>/dev/null
  [ -z "${LOG_PID:-}" ] || kill "$LOG_PID" 2>/dev/null
  exit "$FAILED"
}
wifi_on() {
  adb shell svc wifi enable
  for _ in $(seq 1 40); do
    adb shell ip -4 -o addr show wlan0 2>/dev/null | grep -q inet && return
    sleep 1
  done
  fail "the emulator's Wi-Fi did not come up"; finish
}
wifi_off() {
  adb shell svc wifi disable
  for _ in $(seq 1 20); do
    adb shell ip route get 10.0.2.2 2>/dev/null | grep -q '10\.0\.2\.15' && return
    sleep 1
  done
}
# Relay's key, let in without being asked for, would make every line below worth nothing.
keys_were_checked() {
  # With what was saved as it came: Android 11's log can also end, empty, minutes into a boot.
  local seen; seen="$(cat "${OUT}/adbd-after-restart.txt" 2>/dev/null; adb logcat -d -s adbd | tr -d '\r')"
  grep -q 'Initializing adbwifi TlsConnection\|Starting adbwifi tls handshake\|auth_key=' <<< "$seen" || fail "$1: adbd's log shows no connection at all"
  ! grep -q 'auth not required\|authentication not required' <<< "$seen" || fail "$1: adbd did not check the key"
}
# Relay's button, found the way a person finds it.
vpn_help() {
  adb shell am start -n "${PKG}/.MainActivity" >/dev/null; sleep 3
  ui tap 'Done' 2 2>/dev/null
  # Left open, Relay is still on that page, and nothing there says just "Settings".
  if ui tap 'Settings' 4 2>/dev/null; then need tap 'VPN help.*' 20; sleep 1; fi
}
press_start() {
  vpn_help
  need see '.*Or start Relay.s helper on this phone.*' 90 --scroll
  # The steps are folded while no VPN is on.
  ui see 'Start on this phone' 12 --scroll 2>/dev/null || need tap '.*Or start Relay.s helper on this phone.*' 60 --scroll
  need tap 'Start on this phone' 90 --scroll
}
# Android's own switch, and the question it asks about the network.
wireless_on() {
  adb shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null; sleep 2
  # A tap can be lost, and Android 14 has asked about the network already on the first screen.
  for _ in 1 2 3 4 5; do
    # Just after a restart Android can fail to bring its settings up, and Relay's own screen,
    # which stays in front then, says "Off" as well.
    for _ in 1 2 3 4; do
      adb shell dumpsys window | grep 'mCurrentFocus' | grep -q 'com.android.settings' && break
      adb shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null; sleep 4
    done
    ui see 'Use wireless debugging|Off|Allow' 3 2>/dev/null || need tap 'Wireless debugging' 90 --scroll
    sleep 1
    ui tap 'Use wireless debugging|Off|Allow' 8 2>/dev/null
    ui tap 'Allow' 5 2>/dev/null
    sleep 2
    [ "$(wireless)" = 1 ] && return
  done
  fail "wireless debugging did not turn on"; finish
}
# "Build number" is the last row of a screen whose "Up time" changes every second, and
# uiautomator waits for a screen that stands still. So this one is tapped by its place.
build_number_seven_times() {
  local size w h share
  size="$(adb shell wm size | tr -d '\r' | tail -1)"; size="${size##* }"; w="${size%x*}"; h="${size#*x}"
  for share in 90 87 93 84; do
    adb shell am start -a android.settings.DEVICE_INFO_SETTINGS >/dev/null; sleep 2
    for _ in 1 2 3 4 5 6; do adb shell input swipe $((w / 2)) $((h * 7 / 10)) $((w / 2)) $((h * 2 / 10)) 150; done
    sleep 1
    adb exec-out screencap -p > "${OUT}/build-number.png"
    adb shell "for i in 1 2 3 4 5 6 7 8; do input tap $((w / 2)) $((h * share / 100)); done"
    sleep 1
    [ "$(adb shell settings get global development_settings_enabled | tr -d '\r')" = 1 ] && return
  done
  fail "tapping the build number did not turn developer options on"; finish
}
# Android 14 has the switch on the list as well, so it can be on with that screen not open yet.
pairing_screen() {
  for _ in 1 2 3; do
    ui see "$CODE_SCREEN" 4 2>/dev/null && break
    need tap 'Wireless debugging' 90 --scroll
  done
  need tap "$CODE_SCREEN" 20 --scroll
}
# The Android 11 emulator is given this computer's key in a file of root's, and Android then
# cannot add another to it. On a phone Android makes that file itself. So its own "Revoke"
# removes the file, and this computer pairs again, as any would, to be let in after a restart.
android_owns_the_keys() {
  local code port
  build_number_seven_times
  wireless_on
  adb shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null; sleep 2
  need tap 'Revoke USB debugging authorizations' 90 --scroll
  need tap 'OK' 10
  sleep 1
  pairing_screen
  code="$(ui see '\d{6}' 20)" && port="$(ui see '[\d.]+:\d+' 10)" || { fail "Android showed no code for this computer"; finish; }
  adb forward tcp:47999 "tcp:${port##*:}" >/dev/null
  timeout 30 adb pair 127.0.0.1:47999 "$code" || { fail "this computer could not pair"; finish; }
  adb forward --remove tcp:47999
  sleep 2
  adb shell settings put global adb_wifi_enabled 0
  adb shell settings delete global development_settings_enabled
  adb shell am force-stop com.android.settings
}
wireless() { adb shell settings get global adb_wifi_enabled | tr -d '\r'; }
# $1 the code, into Relay's notification, with Android's own screen left where it is.
type_code() {
  adb shell cmd statusbar expand-notifications; sleep 1
  # Closed when another app's notification is above it.
  ui tap 'Enter code' 6 2>/dev/null || { need pull 'VPN help' 20; need tap 'Enter code' 20; }
  sleep 1
  adb shell input text "$1"
  need tap 'Send' 10
}

echo "== $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell settings delete global development_settings_enabled
adb shell settings put system screen_off_timeout 1800000
adb shell appops set "$VPN" ACTIVATE_VPN allow
# The images without Google Play let any adb key in, and there a phone that is paired and one
# that is not look the same. This one is a locked build, as in a shop. It has no root either.
[ "$(adb shell getprop ro.adb.secure | tr -d '\r')" = 1 ] || { fail "this image lets any adb key in"; finish; }
wifi_on
[ -z "$(starter)" ] || fail "a starter is there before anybody asked for one"
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30 ]; then
  echo "::group::Android's own list of keys"
  android_owns_the_keys
  echo "::endgroup::"
fi

echo "::group::The first time, with Android's code, inside a full-tunnel VPN"
must up UP --es shape full; sleep 2
press_start
need see 'Turn on developer options:.*' 20
# Android opens that screen only to someone who has really tapped seven times.
build_number_seven_times
adb shell am start -n "${PKG}/.MainActivity" >/dev/null
need see 'In developer options, turn on USB debugging, then Wireless debugging\..*' 20
adb exec-out screencap -p > "${OUT}/step-switches.png"
wireless_on
pairing_screen
CODE="$(ui see '\d{6}' 20)" || { fail "Android showed no code"; finish; }
# Another code first: Relay has to say so, and the right one has to work after it.
type_code "$(printf '%06d' $(( (10#$CODE + 1) % 1000000 )))"
need see 'That code did not match\..*' 30
[ -z "$(starter)" ] || fail "a wrong code started the helper"
adb exec-out screencap -p > "${OUT}/step-wrong-code.png"
adb shell cmd statusbar collapse; sleep 1
ui tap 'OK|Got it|Close' 3 2>/dev/null
ui see '\d{6}' 3 2>/dev/null || need tap "$CODE_SCREEN" 20 --scroll
sleep 2
CODE="$(ui see '\d{6}' 20)" || { fail "Android showed no second code"; finish; }
type_code "$CODE"
starter_comes 60 "the helper's starter did not come"
need see 'The helper is ready.*' 30
adb exec-out screencap -p > "${OUT}/step-ready.png"
adb shell cmd statusbar collapse
adb shell run-as "$PKG" ls -la no_backup | tr -d '\r' | grep -q 'local-adb.key' || fail "the pairing was not kept"
adb shell ps -A -o USER,PID,PPID,ARGS | tr -d '\r' | grep -E "$STARTER|47656" | grep -v grep
echo "::endgroup::"

echo "::group::A PC, with wireless debugging and Wi-Fi off again"
adb shell settings put global adb_wifi_enabled 0; sleep 3
[ "$(wireless)" = 0 ] || fail "wireless debugging did not turn off"
open_the_link
sleep 2
[ -n "$(starter)" ] || fail "the starter went with wireless debugging or Wi-Fi"
session "started on the phone" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
[ -n "$(starter)" ] || fail "the starter did not outlive the session"
echo "::endgroup::"

echo "::group::Again, already paired, under lockdown"
adb shell "pkill -f '$STARTER'; pkill -f '127.0.0.1 -[p] 47656'"; sleep 2
[ -z "$(starter)" ] || fail "the starter would not go, so what follows proves nothing"
# Lockdown over a tunnel that is up makes Android connect the VPN again on the same tun0.
# netd can refuse that ("already assigned to netId"), and then nothing enters the VPN.
# So it goes down first, and Android starts it itself, as in shizuku-e2e.sh.
must down DOWN; sleep 2
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
must lockdown LOCKDOWN; sleep 3
session "lockdown, nothing started" own-absent "NOT PAIRED" "${WORK}/vpnlab" pc 127.0.0.1
wifi_on
wireless_on
# The switch is on already, so the button has to be the only tap.
press_start
starter_comes 60 "one tap did not start the helper of a phone that is paired"
need see 'The helper is ready.*' 30 --scroll
wifi_off
session "lockdown, started on the phone" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
echo "::endgroup::"

echo "::group::Again, by starting to share and nothing else"
adb shell "pkill -f '$STARTER'; pkill -f '127.0.0.1 -[p] 47656'"; sleep 2
[ -z "$(starter)" ] || fail "the starter would not go, so what follows proves nothing"
wifi_on
[ "$(wireless)" = 1 ] || wireless_on
adb shell am force-stop "$PKG"
adb shell am start -n "${PKG}/.MainActivity" >/dev/null; sleep 3
need tap 'Start Sharing' 30 --scroll
starter_comes 60 "starting to share did not start the helper of a phone that is paired"
for _ in $(seq 1 30); do adb shell ps -A -o NAME | grep -q "${PKG}:helper" && break; sleep 1; done
adb shell ps -A -o NAME | grep -q "${PKG}:helper" || fail "the helper that came by itself is not used"
adb exec-out screencap -p > "${OUT}/started-by-itself.png"
adb shell am force-stop "$PKG"
echo "::endgroup::"

echo "::group::Kept until the phone restarts"
vpn_help
need see '.*Or start Relay.s helper on this phone.*' 90 --scroll
ui see 'Keep the helper until the phone restarts' 12 --scroll 2>/dev/null || need tap '.*Or start Relay.s helper on this phone.*' 60 --scroll
adb exec-out screencap -p > "${OUT}/step-paired.png"
need tap 'Keep the helper until the phone restarts' 60 --scroll
# Android's daemon restarts for this, and this computer's own connection goes with it.
sleep 8; timeout 60 adb wait-for-device
daemon_said() { adb logcat -d -s adbd | grep -q "$1"; }
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30 ]; then
  # Here Relay asks the daemon to keep listening, and it says that it does. But in this
  # emulator it speaks through the emulator and opens no port, so that is all there is to see.
  daemon_said 'restarting in TCP mode (port = 5555)' || fail "the phone was not told to keep listening"
  need tap 'Keep the helper until the phone restarts' 60 --scroll
else
  # And this one listens there from the start, so it need not be told, and the rest can be seen.
  starter_comes 60 "the helper did not come back after that"
  adb shell settings put global adb_wifi_enabled 0
  wifi_off
  # What a cable pulled out does to a phone: the daemon restarts, and all it started is gone.
  adb shell am force-stop "$PKG"
  adb tcpip 5555; sleep 5; timeout 60 adb wait-for-device
  [ -z "$(starter)" ] || fail "the daemon did not restart, so what follows proves nothing"
  session "lockdown, debugging restarted, no Wi-Fi" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
  vpn_help
  ui see 'Keep the helper until the phone restarts' 12 --scroll 2>/dev/null || need tap '.*Or start Relay.s helper on this phone.*' 60 --scroll
  port_before="$(adb shell getprop service.adb.tcp.port | tr -d '\r')"
  need tap 'Keep the helper until the phone restarts' 60 --scroll
  sleep 8; timeout 60 adb wait-for-device
  # With no USB of its own it goes on listening whatever it is told, so what it was told counts:
  # this property, which closes the port on a phone. The daemon can restart without doing it.
  for _ in $(seq 1 20); do
    port_now="$(adb shell getprop service.adb.tcp.port | tr -d '\r')"
    [ "$port_now" = 0 ] && break; sleep 1
  done
  echo "the daemon's port: ${port_before} before, ${port_now} after"
  [ "$port_before" = 5555 ] && [ "$port_now" = 0 ] || fail "turning it off did not close the port"
  [ -z "$(starter)" ] || fail "the starter stayed without it"
fi
adb shell am force-stop "$PKG"
must down DOWN
must unlocked UNLOCK
echo "::endgroup::"

echo "::group::Another app"
adb shell am startservice -n "${PKG}/.service.HelperSetupService" -a io.relay.app.action.HELPER_SETUP_START 2>&1 | tr -d '\r' | tee "${WORK}/outside"
grep -qi 'not exported' "${WORK}/outside" || fail "something outside Relay could start this"
must refused ASK_HELPER
echo "::endgroup::"

echo "::group::After a real restart of the phone"
adb logcat -d > "${OUT}/before-restart-logcat.txt" 2>/dev/null
keys_were_checked "before the restart"
# Android 11's log sometimes ends a second into the boot, and then nothing can show that adbd
# checked the key. So a line has to come back from it before the rest counts on it.
for n in 1 2 3; do
  adb reboot
  sleep 5
  timeout 240 adb wait-for-device || { fail "the emulator did not come back"; finish; }
  for _ in $(seq 1 120); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
  sleep 10
  adb logcat -d > "${OUT}/boot-${n}-logcat.txt" 2>/dev/null
  echo "boot ${n}: $(wc -c < "${OUT}/boot-${n}-logcat.txt") bytes of log"
  adb logcat -c
  adb shell log -t RelayE2E still-recording; sleep 1
  adb logcat -d -s RelayE2E | grep -q still-recording && break
  echo "Android's log does not record after restart ${n}"; adb logcat -g
done
adb logcat -s adbd > "${OUT}/adbd-after-restart.txt" 2>/dev/null &
LOG_PID=$!
adb shell input keyevent 82
wifi_on
[ -z "$(starter)" ] || fail "a starter outlived a restart, which cannot be"
echo "wireless debugging after the restart: $(wireless)"
press_start
if [ "$(wireless)" != 1 ]; then wireless_on; fi
starter_comes 60 "after a restart the switch alone did not start the helper"
echo "::endgroup::"

echo "::group::Kept, restarted, and started again by a PC on the cable"
# The switch is still on after a restart, and what it opened is not. A PC on the cable has to
# open it again, or the helper it starts ends for good when the cable comes out.
kept_port() { adb shell getprop service.adb.tcp.port | tr -d '\r'; }
keep_is() {
  adb shell am force-stop "$PKG"
  adb shell "run-as $PKG sed -i 's/name=\"keep_helper\" value=\"[a-z]*\"/name=\"keep_helper\" value=\"$1\"/' shared_prefs/relay.xml"
  adb shell run-as "$PKG" cat shared_prefs/relay.xml | grep -q "name=\"keep_helper\" value=\"$1\"" || { fail "the switch could not be set to $1"; finish; }
}
keep_is true
adb shell settings put global adb_wifi_enabled 0
adb usb; sleep 5; timeout 60 adb wait-for-device
[ -z "$(starter)" ] && [ "$(kept_port)" != 5555 ] || fail "the phone is not as after a restart: port '$(kept_port)'"
# Android 14 does not remember this over a restart.
adb shell appops set "$VPN" ACTIVATE_VPN allow
must up UP --es shape full; sleep 2
adb shell am start -n "${PKG}/.MainActivity" >/dev/null; sleep 3
need tap 'Start Sharing' 30 --scroll
sleep 5
[ -z "$(starter)" ] || fail "something else started the helper, so what follows proves nothing"
APK="$(find android/app/build/outputs/apk/debug -name '*x86_64*.apk' | head -1)"
RELAY_CABLE_CERT="$("$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner" verify --print-certs "$APK" \
  | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)"
export RELAY_CABLE_CERT
dotnet test windows/Relay.E2E.Tests/Relay.E2E.Tests.csproj -c Release --no-build \
  --filter Category=Kept --logger "console;verbosity=normal" | tee "${WORK}/kept"
grep -q 'Passed Relay.E2E.Tests.KeptHelperTests' "${WORK}/kept" || fail "the PC did not start a helper that is kept"
timeout 60 adb wait-for-device
echo "the daemon's port: $(kept_port)"
[ "$(kept_port)" = 5555 ] || fail "the PC did not have the phone go on listening"
[ -n "$(starter)" ] || fail "the starter is not there after that"
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" != 30 ]; then
  # Android 11's emulator says that it listens and opens no port (see above).
  first="$(starter)"
  adb tcpip 5555; sleep 5; timeout 60 adb wait-for-device # as a cable pulled out does
  [ "$(starter)" != "$first" ] || fail "the daemon did not restart, so what follows proves nothing"
  starter_comes 60 "the helper did not come back when the cable was out"
  for _ in $(seq 1 30); do adb shell ps -A -o NAME | grep -q "${PKG}:helper" && break; sleep 1; done
  adb shell ps -A -o NAME | grep -q "${PKG}:helper" || fail "the helper that came back is not used"
fi
keep_is false
adb usb; sleep 5; timeout 60 adb wait-for-device
must down DOWN
wireless_on
echo "::endgroup::"

echo "::group::A pairing that Android no longer knows"
adb shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null; sleep 2
for _ in 1 2 3; do
  need tap 'Wireless debugging' 90 --scroll
  ui see "$CODE_SCREEN" 8 2>/dev/null && break
done
need tap 'Relay@this-phone' 20 --scroll
# A tap can be lost here too, and a pairing Android still has would rightly start the helper.
for _ in 1 2 3; do
  need tap 'Forget' 20
  sleep 2
  ui see 'Forget' 1 2>/dev/null || break
done
adb shell "pkill -f '$STARTER'; pkill -f '127.0.0.1 -[p] 47656'"
press_start
need see 'Open Wireless debugging and tap .Pair device with pairing code.\..*' 40 --scroll
[ -z "$(starter)" ] || fail "a key the phone had forgotten started the helper"
adb shell run-as "$PKG" ls no_backup | grep -q 'local-adb.key' || fail "a refusal deleted the pairing"
echo "::endgroup::"

echo "::group::Forgetting the pairing"
vpn_help
need tap 'Forget the wireless debugging key' 90 --scroll
sleep 1
adb shell run-as "$PKG" ls no_backup | grep -q 'local-adb' && fail "the key is still there"
keys_were_checked "after the restart"
echo "::endgroup::"
finish
