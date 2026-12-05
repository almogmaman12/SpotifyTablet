# Performance verification

## Visual compatibility contract

The reference is commit `b643fbaa3bd37f00f255d5b4941407340bf00587` (all original branch history). Do not change layout resources, fonts, colors, assets, rendering formulas, glow, animation timing, or default user preferences as a performance shortcut. The CI resource parity check is necessary but is **not** proof of pixel-identical output.

## Repeatable device checks

Use the same physical tablet, release configuration, brightness, refresh rate, font scale, lyric provider, network, playback timestamps and settings for both builds. Keep the device temperature comparable. For side-by-side tests build from the reference and current main, using the same local.properties and signing configuration; back up settings first. Do not commit private settings or credentials.

- Capture screenshots using `adb exec-out screencap -p > capture.png` at fixed paused timestamps, across both dashboard layouts, clock/AOD, settings, full/minimal/simple/Apple Music styles, word/line/static lyrics, RTL, romanization, translation, emoji and wrapped lines. Exclude only external time/weather content when comparing.
- Record animation video and inspect frame pacing, transitions, seeking, scroll and pause/resume at identical playback positions. Test on 60 Hz and the tablet's actual refresh rate.
- Use `adb shell dumpsys meminfo com.almog.spotifytablet` for PSS, graphics and native heap. Sample every 5 minutes over 24 hours; compare warm-up and steady-state trends.
- Use `adb shell dumpsys gfxinfo com.almog.spotifytablet reset` then `adb shell dumpsys gfxinfo com.almog.spotifytablet framestats` after identical playback segments. Collect median/p95 frame time and jank. Use Perfetto for CPU scheduling, allocation and GC diagnosis.
- Compare thread counts from the existing diagnostics after repeated activity recreation and AOD calendar refresh. Test rapid skipping, switching sources, waking, idle playback, browser disconnect/reconnect, and network errors.
- Measure cold startup with `adb shell am start -W -S com.almog.spotifytablet/.MainActivity`, repeating each test at least 10 times. Record APK size from CI artifacts.
- Repeat memory and responsiveness checks with lyrics prefetch on/off and with many lyrics source combinations; validate no lost lyrics or stalled source upgrades.

## Acceptance

No reproducible differences in static screenshots under matching conditions, no loss of existing animations or features, no increase in dropped frames, stable memory after warm-up, no extra process restarts, and stable thread counts. Retain the memory restart safety net until long-run data establishes that it is unnecessary.

Do not report measured gains until these checks actually run on representative hardware. The GitHub workflow verifies builds, JVM tests, APK size and resource parity; it cannot establish runtime pixel parity or 24-hour endurance.


## Device collection script

Run `python tools/device_performance.py collect --out results/baseline --seconds 86400 --interval 300` on a computer connected to the target tablet with ADB. Repeat with the optimized APK into a different directory. It collects process memory, frame statistics, thermal state, battery state, PID (and screenshots only if you pass `--screenshot`), but does not install anything, reset the device, change settings or upload results. Use `python tools/device_performance.py compare baseline.png optimized.png` to compare fixed screenshots by decoded pixels (requires Pillow). Capture at the exact same static playback state; differences in clock or other live data are not rendering regressions. Results remain local.

The new performance policy sleeps the mobile animation loop while hidden under the opaque AOD clock or stopped; legacy web/native rendering paths retain their original behavior. Routine GC is pressure-triggered; the emergency memory guard remains enabled. Provider lookups share exact matching in-flight requests and limit concurrency to eight per source manager; enabled providers and ranking are unchanged. Thermal/memory pressure may limit queue prefetch to one track. The experimental minified release remains opt-in until validated on hardware.

## Automatic on-device profiler

The existing Health page now has a Performance section. The memory diagnostic worker records numeric PSS, Java/native/graphics memory, process CPU (100% = one core), threads, file descriptors, Android thermal status, and aggregated main-window FrameMetrics approximately every minute. FrameMetrics GPU duration is available only where Android supplies it (API 31+). Deadline overruns are not identical to dropped display frames; dropped metric callbacks are separately counted. The first-draw measurement is a process-start-to-first-window-draw callback proxy, not fully interactive startup time. No content, titles, URLs or credentials are collected. Data stays in private app storage, in a bounded rolling 24-hour TSV file, survives process restarts, and is not uploaded. Reports include observed process sessions, not a complete count of crashes; the existing Health exit section still reports Android exit reasons. Gaps while the process is stopped are not measurements. Memory growth compares median windows within the same process after warm-up; it is an investigation hint, not proof or attribution of a leak, and does not trigger restarts or change quality.

The performance card can be long-pressed to copy the numeric summary. Samples append to a small private journal and compact roughly hourly. The screenshot suite is automated with `python tools/device_performance.py compare-suite results/reference results/candidate --diff-dir results/diffs --report results/comparison.json`. Every PNG must have a matching relative filename; a missing image, dimension mismatch or any changed RGB pixel fails the suite. Capture real screenshots under identical conditions first; CI tests the comparator using synthetic fixtures, not the visual appearance of the real app. No baseline screenshots are fabricated.
