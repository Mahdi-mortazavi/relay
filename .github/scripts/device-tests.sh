#!/usr/bin/env bash
# Runs the instrumented suite on the booted emulator and collects the evidence
# the tests wrote (screenshots of every state, the pairing payload, a journal).
#
# Usage: device-tests.sh <output-directory>
set -euo pipefail

OUT="${1:?usage: device-tests.sh <output-directory>}"
PKG=io.relay.app
# Internal storage, read through run-as: scoped storage hides an app's external
# files directory from the shell user on API 30+, so adb pull silently returned
# nothing and every artifact came back empty.
EVIDENCE="files/e2e"

mkdir -p "$OUT"

# Applies to *every* Gradle invocation below, not just the install: passing it
# with -P on one command and not the next made Gradle rebuild the APK arm64-only
# for the test task, and AGP then reported "0 of 1 connected devices compatible".
export ORG_GRADLE_PROJECT_relayTestAbis=true

echo "::group::Device under test"
adb shell getprop ro.build.version.release | tr -d '\r' | sed 's/^/Android /'
adb shell getprop ro.build.version.sdk | tr -d '\r' | sed 's/^/API /'
echo "::endgroup::"

collect() {
  echo "::group::Collect evidence"
  # File-by-file through run-as. `tar` is not dependable inside a run-as shell,
  # and when it failed the artifact came back with nothing and no explanation.
  local names
  # Plain argv, no `sh -c`: adb joins its arguments into one string for the
  # device shell, which would re-parse any redirect or quoting inside it.
  # Filtered to plain filenames. adb reports a failed `run-as` on stdout, so an
  # unfiltered listing once produced a "file" called
  # "run-as: unknown package: io.relay.app" — whose colons made the artifact
  # upload reject the whole job, turning a green test run red.
  names="$(adb exec-out run-as "$PKG" ls -1 files/e2e 2>/dev/null \
    | tr -d '\r' | grep -E '^[A-Za-z0-9._-]+$' || true)"
  if [ -z "$names" ]; then
    echo "No device evidence found. What the app data directory holds:"
    adb exec-out run-as "$PKG" ls -la files 2>&1 | head -20 || true
  else
    mkdir -p "${OUT}/device"
    while IFS= read -r name; do
      [ -n "$name" ] || continue
      # exec-out, not shell: these are PNGs and must not be LF-translated.
      adb exec-out run-as "$PKG" cat "files/e2e/${name}" > "${OUT}/device/${name}" 2>/dev/null || true
    done <<< "$names"
  fi
  timeout 120 adb logcat -d > "${OUT}/logcat.txt" 2>/dev/null || echo "logcat unavailable"
  ls -R "$OUT" || true
  echo "::endgroup::"
}

trap collect EXIT

echo "::group::Install"
( cd android && ./gradlew --no-daemon installDebug installDebugAndroidTest )
# Pre-granted so the journey test measures the app, not the platform's
# permission dialog. Absent below API 33, where the grant simply fails.
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell run-as "$PKG" rm -rf "$EVIDENCE" 2>/dev/null || true
echo "::endgroup::"

# On an emulator of its own, beside the one that runs everything below.
if [ "${RELAY_SUITE:-}" = own-helper ]; then
  .github/scripts/own-helper-e2e.sh "$OUT"
  exit
fi
if [ "${RELAY_SUITE:-}" = phone-start ]; then
  .github/scripts/phone-start-e2e.sh "$OUT"
  exit
fi

# What this emulator runs, and what must have run on it. The screens have one to themselves.
if [ "${RELAY_SUITE:-}" = screens ]; then
  # No "Pixel Launcher isn't responding" on top of the pictures. The test looks for one as well.
  adb shell settings put global hide_error_dialogs 1
  ONLY=(-Pandroid.testInstrumentationRunnerArguments.class=io.relay.app.e2e.ScreensTest)
  REQUIRED="io.relay.app.e2e.ScreensTest"         # every screen, in both languages, themes and sizes
else
  ONLY=(-Pandroid.testInstrumentationRunnerArguments.notClass=io.relay.app.e2e.ScreensTest)
  REQUIRED="
    io.relay.app.e2e.GoldenJourneyTest      # the journey a person takes
    io.relay.app.e2e.FullModeTest           # Full Mode really starting on a device
    io.relay.app.e2e.LanguageTest           # a new language, and an older Relay's settings
    io.relay.app.e2e.LocalAdbKeyTest        # the key to the phone's own adb, in the real Keystore
    io.relay.app.e2e.PairingDiscoveryTest   # the PC being able to find the phone at all
  "

# Its own verdicts and exit status, so it is not in the class list above: what
# it needs is two UIDs, a VPN app and a host that asks, not a test runner.
echo "::group::What a VPN does to Relay's answers"
.github/scripts/vpn-reply-path.sh "$OUT"
echo "::endgroup::"

# The same VPN, with Relay itself, a real Shizuku server and the USB cable. Also its own verdict:
# every session in it, including the ones that must fail, is named there.
echo "Relay's LAN helper and USB cable under a VPN"
.github/scripts/shizuku-e2e.sh "$OUT"
fi

echo "::group::Instrumented tests"
# The host-harness test needs the host side of the workflow driving it; it runs
# in the cross-platform job instead.
# leaveApksInstalledAfterRun: AGP uninstalls both APKs when the connected run
# finishes, which takes the app's data directory with it. run-as then failed
# with "unknown package" and every evidence artifact came back empty.
( cd android && ./gradlew --no-daemon connectedDebugAndroidTest \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
    -Pandroid.testInstrumentationRunnerArguments.notAnnotation=io.relay.app.e2e.HostHarness \
    "${ONLY[@]}" )
echo "::endgroup::"

# A green Gradle run means "nothing failed", which is also what an empty run
# looks like. The endpoint's own suite already went green on a device once
# while the only tests that mattered had skipped themselves, so the classes
# this job exists to run are named here and checked against the results.
echo "::group::What actually ran"
REQUIRED="$REQUIRED" python3 - <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET

required = {line.split("#")[0].strip() for line in os.environ["REQUIRED"].splitlines()} - {""}

files = glob.glob("android/app/build/outputs/androidTest-results/**/*.xml", recursive=True)
if not files:
    sys.exit("::error::No instrumented results were written at all.")

ran, bad = {}, []
for path in files:
    for case in ET.parse(path).getroot().iter("testcase"):
        name = case.get("classname", "")
        ran[name] = ran.get(name, 0) + 1
        if case.find("failure") is not None or case.find("error") is not None:
            bad.append(f"{name}.{case.get('name')}")
        if case.find("skipped") is not None:
            bad.append(f"{name}.{case.get('name')} (skipped)")

for name, count in sorted(ran.items()):
    print(f"  {name}: {count}")

problems = [f"::error::{case} did not pass." for case in bad]
problems += [f"::error::{name} never ran on this device." for name in sorted(required - set(ran))]
if problems:
    sys.exit("\n".join(problems))
print(f"OK: {sum(ran.values())} instrumented tests ran, including {", ".join(sorted(required))}.")
PY
echo "::endgroup::"
