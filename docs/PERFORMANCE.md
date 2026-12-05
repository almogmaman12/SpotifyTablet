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
