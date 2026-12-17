# Beeper fork of FFmpegKitNext

This fork builds the FFmpeg xcframeworks of the Beeper iOS app (beeper/beeper, `ios/Packages/AppRoot/Package.swift`).
## Branches

- `main` is the Beeper branch: upstream FFmpegKitNext `development` plus the changes below and macOS CI jobs on
  Blacksmith runners. Pull requests and releases target it.
- `development` is an unmodified copy of upstream's `development`, which we merge from (see "Merging upstream").
- `beeper/main` is a leftover from before `main` took over; it stays only while open pull requests still target it.

Only the iOS build is maintained here; the other platforms are upstream code. The `web build scripts` and `windows build
scripts` workflows are disabled in the repository settings (`gh workflow disable`) because upstream hasn't migrated its
web and Windows libraries to FFmpeg n9.1 yet (their `fftools/cmdutils.c` still includes `compat/va_copy.h`, which n9.1
removed). Turn them back on with `gh workflow enable` once an upstream merge brings that migration.

## What differs from upstream

- `scripts/apple/beeper-components.sh`: FFmpeg is configured with `--disable-everything` and an allowlist of the
  decoders, encoders, (de)muxers, filters, parsers, bitstream filters, protocols and the `lavfi` input device the app's
  own command lines and its on-device bridges (`go.mau.fi/util/ffmpeg`) use, plus `--enable-lto`,
  `--disable-i8mm` and `--disable-dotprod`. `scripts/apple/ffmpeg.sh` sources it. Before removing a component, grep
  every `MediaTranscoder` / `NativeFFmpegExecutor` caller in beeper/beeper and every `ffmpeg.Convert*` call in the
  bridges that `sdk/go.mod` pins.
- `scripts/apple/libvpx.sh`: arm64 slices build libvpx with `--disable-sve --disable-sve2` (Apple CPUs have neither).
- `scripts/function-ios.sh`: ffmpeg-kit compiles with `-std=c17` (the standard FFmpeg's own configure uses for the
  fftools sources) instead of `-std=c99`.
- `apple/src/FFmpegKitConfig.m`, `AbstractSession.m`: the session history never evicts a session that is running or
  still has log/statistics messages in transit, and a session evicted while it waited to run is added back when it
  starts. Log and statistics callbacks find their session through the history, so with more than
  `sessionHistorySize` (10) sessions at once, evicted sessions lost all their logs and statistics, and FFprobe
  sessions completed with empty output. The history can now exceed `sessionHistorySize` by the number of sessions
  running at the same time.
- `build-ios.sh`, `release-ios.sh`, `beeper/test/`, `.github/workflows/beeper-ios.yml` and this file.

## Building

On a Mac with Xcode (the app uses 27.2) and Homebrew:

```sh
brew install autoconf automake libtool pkg-config nasm meson ninja gnu-sed bison gettext
./build-ios.sh
beeper/test/run-ios-tests.sh
```

`build-ios.sh` builds the arm64 device and arm64 simulator slices for iOS 17.0+ (about 20 minutes on a 5-core runner)
and writes `prebuilt/beeper-ios/<framework>.xcframework.zip` plus `checksums.txt`. Extra arguments go to `ios.sh`;
`--skip=ffmpeg` rebuilds only ffmpeg-kit after a full build. `run-ios-tests.sh` compiles each `beeper/test/*_test.m`
against the simulator slices and runs it in an iOS simulator.

To try a build in the app before releasing it, point the binary targets in `ios/Packages/AppRoot/Package.swift` at the
unzipped xcframeworks with `.binaryTarget(name: framework, path: "<dir>/\(framework).xcframework")`.

## Releasing

Releases are tagged `<major.minor>-<n>`, e.g. `9.1-1`, like beeper/ffmpeg-kit's Android releases. `<major.minor>` is
`FFmpegKitVersion` in `apple/src/FFmpegKitConfig.m` without its patch number (`9.1.0` gives `9.1`) and `<n>` counts
releases of it. Upstream tags all start with `v` (`v9.0.2`, `v8.1.1.windows`), so they can't collide. Never re-upload
assets to a published release: the app pins every zip by checksum. Publish a new `<n>` instead.

From a pushed commit on `main`:

- `./release-ios.sh 9.1-<n>` builds locally, pushes the tag, creates the GitHub release with the eight zips
  and `checksums.txt`, and prints the `swift package compute-checksum` values.
- `./release-ios.sh --ci 9.1-<n>` pushes the tag and starts the `beeper ios` workflow with `publish=true`,
  which builds, tests and publishes the release on the `xcode-27` runner.

Then update `ffmpegRelease` and `ffmpegFrameworks` in beeper/beeper's `ios/Packages/AppRoot/Package.swift` from the
release notes.

## Merging upstream

Keep upstream history: merge, don't rebase or squash, so the next merge only brings new upstream commits. First bring
the fork's `development` up to upstream (it must stay a fast-forward copy), then merge it into `main` in a pull request:

```sh
git remote add upstream https://github.com/arthenica/ffmpeg-kit-next   # once
git fetch upstream origin
git push origin upstream/development:refs/heads/development
git checkout -b merge-upstream origin/main
git merge --no-ff origin/development    # or an upstream release tag
git push origin merge-upstream
```

The repository only allows squash merges, which would drop upstream's history. Once the pull request's CI has passed,
land it by fast-forwarding `main` to the merge commit (`git push origin merge-upstream:main`, no force push); GitHub
then marks the pull request as merged.

Conflicts are most likely in `scripts/apple/ffmpeg.sh` (the `beeper-components.sh` hook next to the `./configure`
call), `scripts/apple/libvpx.sh`, `scripts/function-ios.sh` and the session history code in `FFmpegKitConfig.m`. After
an FFmpeg bump, check `build.log` for allowlist names configure no longer knows ("did not match anything"), grep the
app's and the bridges' arguments for options the new FFmpeg removed (`-vsync` no longer exists in 9.x, for example), then
build, run `beeper/test/run-ios-tests.sh`, build the app against the new frameworks and release.
