# Beeper Android build

This fork builds the FFmpeg AAR of the Beeper Android app as `com.beeper:ffmpeg-kit-next`. On top of upstream it adds
isolated worker processes, a component allowlist, debug info for crash symbolization, a session history fix and a
release workflow. Everything is in new files except the hook lines listed under "Changes to upstream files".

## Building

On Linux with the Android SDK, NDK 28.1.13356709 and the packages from the "install build tools" step of
`.github/workflows/beeper-android.yml`:

```sh
export ANDROID_NDK_ROOT=$ANDROID_SDK_ROOT/ndk/28.1.13356709
./build-android.sh
```

`build-android.sh` enables the external libraries the app needs (dav1d, lame, libtheora, libvpx, libwebp,
openh264, opus, MediaCodec, zlib), adds line tables for symbolizing crashes, and passes extra arguments to
`android.sh`, e.g. `--disable-arch-arm-v7a` for a faster local build. The AAR ends up in
`android/ffmpeg-kit-next-android-lib/build/outputs/aar/`. To try it in the app, publish it to `~/.m2`:

```sh
cd android && VERSION=9.1-0-local ./gradlew -I ../beeper/android/publish.gradle publishReleasePublicationToMavenLocal
```

## Releasing

Releases are tagged `android-<major.minor>-<n>`, e.g. `android-9.1-1`, where `<major.minor>` is the FFmpeg version.
`./release-android.sh 9.1-<n>` creates the tag; pushing it makes the `beeper android` workflow build, check and
publish `com.beeper:ffmpeg-kit-next:9.1-<n>` to this repository's GitHub Packages registry and attach the AAR to a
GitHub release. Published versions can't be replaced; publish a new `<n>` instead.

## Isolated worker processes

On Android, the app can run every FFmpeg and FFprobe execution in an isolated worker process instead of its own
process. A crash in FFmpeg then only kills the worker, and code running in a worker can't read the app's files,
since isolated processes have no permissions of their own.

The feature is off until the app enables it. Call this once in the app's main process:

```kotlin
FFmpegKitWorkers.init(context) // one worker per CPU core, at most 8
```

`init()` throws if `FFmpegKitConfig`'s native callbacks changed (see below), so that breaks at app start instead of
during an execution. Calls in other processes, including the workers themselves, have no effect, and sessions in
those processes keep running in-process. Everything else uses the regular API: `FFmpegKit`, `FFprobeKit`,
`FFmpegKitConfig` and the session objects behave the same, and `FFmpegKit.cancel()` reaches executions in workers.

- `FFmpegKitWorkers` (calling process) runs each session on the thread that would have run it in-process, waits for a
  free worker, binds it on first use and unbinds it after a minute without use. Logs and statistics arrive through
  `FFmpegKitConfig`'s own native callbacks, so session callbacks, global callbacks and log redirection work as usual.
- `FFmpegKitWorker` (the `:ffmpeg0` to `:ffmpeg7` services in the library manifest) runs the execution through the
  regular session API in its own process, one execution at a time, and forwards logs and statistics.
- Files: FFmpeg's file protocol calls `av_set_file_open` / `av_set_file_check` hooks, which `libffmpegkitworker` sets
  in workers. The worker asks the calling process to open the file, which allows only the absolute paths of the
  execution's arguments (`FileAllowlist`): inputs after `-i` read-only, outputs writable, and image sequences
  (`%05d`) matching their pattern. Named pipes from `registerNewFFmpegPipe` are copied through anonymous pipes.
  `ffkitsaf:` urls are opened the same way.
- Crashes: Android drops tombstones of isolated processes, so `libffmpegkitworker` installs a crash handler that
  writes a debuggerd-style backtrace. The session fails with "FFmpegKit worker process … died." followed by that
  backtrace, which `ndk-stack` can symbolize with the unstripped libraries of the release's AAR.

Not supported in workers:

- `ffkitmem:` and `ffkitstream:` urls (`FFmpegKitInputBuffer`, `FFmpegKitOutputBuffer`, `FFmpegKitStreamInput`,
  `FFmpegKitStreamOutput`): their data lives in the calling process.
- Environment variables set with `FFmpegKitConfig.setEnvironmentVariable` and signals ignored with
  `FFmpegKitConfig.ignoreSignal` apply to the calling process only. The log level is passed on.
- Files that FFmpeg opens by a name that isn't among the arguments, such as `concat` lists or `subtitles=` filter
  paths, are refused.

## Component allowlist

`scripts/android/beeper-ffmpeg.sh` configures FFmpeg with `--disable-everything` plus the decoders, encoders,
(de)muxers, filters, parsers, bitstream filters, protocols and the `lavfi` input device the app's own command lines and
its on-device bridges use. Before removing a component, grep every FFmpeg call in the app and in the bridges it ships.
After an FFmpeg bump, check `build.log` for names configure no longer knows ("did not match anything").

## Session history

Log and statistics callbacks find their session through the session history, which upstream trims to
`sessionHistorySize` (10) sessions regardless of their state. With more sessions waiting or running at once, the
evicted ones lost all their logs and statistics. Running sessions and sessions that ended in the last 5 seconds are no
longer evicted, and a session evicted while it waited is added back when it starts running
(`FFmpegKitConfig.deleteExpiredSessionsLocked`, `AbstractSession.startRunning`).

## Changes to upstream files

To keep merges of upstream easy, the edits to upstream files are kept to these lines, each marked with "Beeper":

- `scripts/android/ffmpeg.sh`: sources `scripts/android/beeper-ffmpeg.sh` after the FFmpeg customizations, which
  applies `tools/protocols/beeper/` (the file protocol hooks), keeps debug info and adds the component allowlist.
- `android/jni/Android.mk`: includes `android/jni/beeper.mk` after `build.mk`. It disables stripping for all
  modules and builds `libffmpegkitworker`.
- `android/ffmpeg-kit-next-android-lib/build.gradle`: `buildFeatures { aidl true }` and `keepDebugSymbols`.
- `android/ffmpeg-kit-next-android-lib/src/main/AndroidManifest.xml`: the worker services.
- `FFmpegKitConfig.kt`: one line at the top of `runFFmpegSession`, `runFFprobeSession` and
  `runMediaInformationSession` that hands the session to `FFmpegKitWorkers.run()`, and the eviction rule in
  `deleteExpiredSessionsLocked`.
- `AbstractSession.kt`: `startRunning()` adds the session back to the history.
- `FFmpegKit.kt`: one line in each `cancel()` that calls `FFmpegKitWorkers.cancel()`.

`FFmpegKitWorkers` calls `FFmpegKitConfig`'s private `log`, `statistics`, `safOpen` and `safClose` through
reflection. The native library calls them by these names too, and `consumer-rules.pro` keeps them.
`FFmpegKitWorkersTest` fails if they change.

## Merging upstream

Merge, don't rebase, so the next merge only brings new upstream commits:

```sh
git remote add upstream https://github.com/arthenica/ffmpeg-kit-next   # once
git fetch upstream
git checkout -b merge-upstream origin/beeper/main
git merge upstream/development
```

After merging, check that:

- `run*Session` in `FFmpegKitConfig.kt` are still the only places that call `nativeFFmpegExecute`,
  `nativeFFprobeExecute` and `nativeFFprobeGetMediaInformation`, and that the hook lines are still at their top.
- `tools/protocols/beeper/libavformat_file_hooks.patch` still applies to the new FFmpeg's `libavformat/file.c`.
  The build fails at `beeper-ffmpeg.sh` if it doesn't.
- `./gradlew ffmpeg-kit-next-android-lib:testReleaseUnitTest` passes in `android/`, then build, try the AAR in the
  app and release.
