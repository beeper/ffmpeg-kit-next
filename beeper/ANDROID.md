# Android: isolated worker processes

On Android, this fork can run every FFmpeg and FFprobe execution in an isolated worker process instead of the app's
process. A crash in FFmpeg then only kills the worker, and code running in a worker can't read the app's files, since
isolated processes have no permissions of their own.

The feature is off until the app enables it. Call this once in the app's main process:

```kotlin
FFmpegKitWorkers.init(context) // one worker per CPU core, at most 8
```

Calls in other processes, including the workers themselves, have no effect, and sessions in those processes keep
running in-process. Everything else uses the regular API: `FFmpegKit`, `FFprobeKit`, `FFmpegKitConfig` and the
session objects behave the same, and `FFmpegKit.cancel()` reaches executions in workers.

## How it works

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
  backtrace, which `ndk-stack` can symbolize with the unstripped libraries.

## Not supported in workers

- `ffkitmem:` and `ffkitstream:` urls (`FFmpegKitInputBuffer`, `FFmpegKitOutputBuffer`, `FFmpegKitStreamInput`,
  `FFmpegKitStreamOutput`): their data lives in the calling process.
- Environment variables set with `FFmpegKitConfig.setEnvironmentVariable` and signals ignored with
  `FFmpegKitConfig.ignoreSignal` apply to the calling process only. The log level is passed on.
- Files that FFmpeg opens by a name that isn't among the arguments, such as `concat` lists or `subtitles=` filter
  paths, are refused.

## Changes to upstream files

Everything else is in new files. To keep merges of upstream easy, the edits to upstream files are kept to these
lines, each marked with "Beeper":

- `scripts/android/ffmpeg.sh`: sources `scripts/android/beeper-ffmpeg.sh` at the end of the FFmpeg customizations.
  It applies `tools/protocols/beeper/` (the file protocol hooks).
- `android/jni/Android.mk`: includes `android/jni/beeper.mk` at the end, which builds `libffmpegkitworker`.
- `android/ffmpeg-kit-next-android-lib/build.gradle`: `buildFeatures { aidl true }`.
- `android/ffmpeg-kit-next-android-lib/src/main/AndroidManifest.xml`: the worker services.
- `FFmpegKitConfig.kt`: one line at the top of `runFFmpegSession`, `runFFprobeSession` and
  `runMediaInformationSession` that hands the session to `FFmpegKitWorkers.run()`.
- `FFmpegKit.kt`: one line in each `cancel()` that calls `FFmpegKitWorkers.cancel()`.

`FFmpegKitWorkers` calls `FFmpegKitConfig`'s private `log`, `statistics`, `safOpen` and `safClose` through
reflection. The native library calls them by these names too, and `consumer-rules.pro` keeps them.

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
- The native callbacks `log`, `statistics`, `safOpen` and `safClose` kept their signatures (see
  `consumer-rules.pro`).
- `tools/protocols/beeper/libavformat_file_hooks.patch` still applies to the new FFmpeg's `libavformat/file.c`.
  The build fails at `beeper-ffmpeg.sh` if it doesn't.
- `./gradlew ffmpeg-kit-next-android-lib:testReleaseUnitTest` passes in `android/`.
