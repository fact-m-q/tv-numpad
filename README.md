# TV Numpad

**English** | [日本語](README.ja.md)

Use a cheap USB numpad as a playback remote for Google TV: seek, change speed, skip openings and more with one key. It runs entirely on the TV, with no root and no PC needed after setup.

Supported apps:

- **DMM TV** (`com.dmm.app.androidtv`)
- **YouTube for Android TV** (`com.google.android.youtube.tv`)

Other apps that expose a media session get basic controls only (play/pause, seek, next/previous), and this is untested.

> Unofficial project, not affiliated with DMM, Google or ELECOM. It depends on the screen layout of each app, so an app update can break it.

## Key map

| Key | DMM TV | YouTube |
|---|---|---|
| `5` | Play / pause | Play / pause |
| `4` / `6` | -10 s / +10 s | -10 s / +10 s |
| `1` / `3` | -30 s / +30 s | -30 s / +30 s |
| `2` / `8` | -90 s / +90 s | -90 s / +90 s |
| `+` / `-` | Speed one step up / down | Speed one step up / down |
| `*` / `0` / `/` | 1.0x / 1.5x / 2.0x | 1.0x / 1.5x / 2.0x |
| `Enter` | Skip opening / ending | Play / pause |
| `Tab` | Next episode | Next video |
| `.` | Restart from the beginning | Previous video |
| `7` / `9` | Volume down / up | Volume down / up |
| `Backspace` | Back | Back |

To change the layout, edit `dispatchKeyCode()` in [TvNumpadAccessibilityService.java](src/com/tvnumpad/TvNumpadAccessibilityService.java).

## Tested with

- Google TV Streamer, Android 14 (API 34)
- ELECOM TK-TDM017BK (2.4 GHz USB receiver): [Amazon.co.jp](https://link.amazon/B03KFvwgl) **(ad / affiliate link)**
- DMM TV 2.62.0, YouTube for Android TV 8.03.302

> As an Amazon Associate, 音質派 earns from qualifying purchases.

Android 13 (API 33) or later is required. YouTube speed control was calibrated on 1920x1080 screenshots.

## Build (Windows)

You need JDK 17 and the Android SDK in `%LOCALAPPDATA%\Android\Sdk`, with `platforms;android-34` and `build-tools;34.0.0`. Gradle is not used.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

The APK is written to `build\tv-numpad.apk`. The first build creates a `debug.keystore`. Keep it, because updating the installed app requires the same key.

## Install

Enable developer options and wireless or USB debugging on the TV, then:

```
adb connect <TV_IP>:5555
adb install -r build/tv-numpad.apk
adb shell cmd notification allow_listener com.tvnumpad/com.tvnumpad.MediaNotificationListener
```

Next, enable the accessibility service. **Check the current value first**, because the setting is a single list and writing it replaces everything in it:

```
adb shell settings get secure enabled_accessibility_services
```

If it prints `null` or nothing:

```
adb shell settings put secure enabled_accessibility_services com.tvnumpad/.TvNumpadAccessibilityService
```

If it prints other services, keep them and separate with `:`:

```
adb shell settings put secure enabled_accessibility_services <EXISTING>:com.tvnumpad/.TvNumpadAccessibilityService
```

Finally:

```
adb shell settings put secure accessibility_enabled 1
```

## Permissions and privacy

- **Accessibility service**: receives numpad keys, presses buttons in DMM TV, and takes screenshots to locate the YouTube speed menu. Screenshots are processed in memory and never saved.
- **Notification access**: required by Android to control media sessions. The app does not read notification contents.
- The app does not request the internet permission.

Known limitations:

- **It reacts to any external keyboard**, not just the numpad, except for a short list of built-in remotes.
- **Key presses from those keyboards are written to the system log** (`logcat`, tag `TvNumpad`). Do not type passwords on an external keyboard while the service is on.
- The debug broadcast below has no permission check, so any app installed on the TV can send these playback commands.

## Debugging

```
adb logcat -s TvNumpad
adb shell am broadcast -a com.tvnumpad.STATUS
adb shell am broadcast -a com.tvnumpad.ACTION --es cmd seek_fwd --ei sec 30
adb shell am broadcast -a com.tvnumpad.ACTION --es cmd speed_set --ef value 1.5
```

## How it works

- **Seek and play/pause** use the app's `MediaSession`.
- **DMM TV speed, skip and next** click the on-screen buttons by view ID.
- **YouTube speed** has no API and no readable UI tree, so the app opens the settings menu with D-pad actions and checks screenshots to confirm which menu and row it is on.

## License

[MIT](LICENSE)
