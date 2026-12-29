---
name: release
description: Cut a Relay release, from a green branch to a checked download.
disable-model-invocation: true
---

# Releasing Relay

[`docs/release.md`](../../../docs/release.md) says how the pipeline works. This is the order, with
the things that have gone wrong.

1. **Text first, in the same pull request.** `CHANGELOG.md` gets `## [X.Y.Z] — date` under an empty
   `[Unreleased]`. `fastlane/metadata/android/{en-US,fa}/changelogs/<versionCode>.txt`, where the code is
   `X*10000 + Y*100 + Z`, 500 characters at most.
2. **Every check green on the head that will be merged.** Read a failure before running it again.
   429 from Maven and an emulator that does not boot are the runner's; anything else is Relay's until
   the evidence says otherwise.
3. **A review by somebody who did not write it**: the `relay-reviewer` agent on `origin/main...HEAD`.
4. **Merge** with a merge commit, pinned to that head.
5. **Dispatch `release.yml` on `main`** with the version and `publish=true`. A version with a hyphen is
   a pre-release, and no updater offers it.
6. **Notes**: replace the generated ones. What changed for a person, English and Persian, a download
   table, and what is not proved yet.
7. **Look at what was published**: `releases/latest` is this version, `SHA256SUMS.txt` matches the
   digests, the README's download links answer 200, and the install matrix is green.

An updater compares numbers only: a beta of X.Y.Z takes itself for X.Y.Z and is not offered it. If
people run a beta, the final version needs a higher number.
