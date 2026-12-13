# Joint Remote

Companion to [Joint Launcher](https://github.com/mauriporte/joint-launcher): one app on the phone, the tablet and the
TV, plus a Wear OS watch app, that lets each device control the others.

- **Remote:** D-pad, OK, Back, Home, volume and media keys, and text into the focused field.
  The TV gets real key presses through Google TV's own remote protocol (pair once with the code the TV shows);
  the tablet and phone through Joint Remote's accessibility service.
- **Links:** share a link to Joint Remote, or *Paste & send link*: it lands on the other device already copied,
  with a notification to open it (on the TV, an on-screen message; *Paste & open on the TV* opens it there).
- **Files:** *Send a file with Blip* hands the files to Blip's own share screen.
- **Order:** hold a device and drag it to rearrange the list; the widget and the watch follow it.
- **Music:** on every remote, *Open Flux Music* / *Open projectM* (over whatever is playing, as an overlay, where the app allows it), plus projectM's previous / lock / next visual.
- **Music sharing:** while something plays, the device's output levels and wave go out on UDP 47777 (FXM1 / FXW1) for Flux Music and projectM visualizers on the LAN. Needs `adb shell pm grant com.mau.remote android.permission.RECORD_AUDIO`.
- **Global Player API:** a ContentProvider (`content://com.mau.remote.now/devices`, signature-protected) that Joint Launcher's widget uses to show and control what plays on every paired device.
- **Voice assistant playback (Home Assistant):** a Home Assistant integration can play spoken answers and stored clips in the background (`/ha/…` on the device's port, with its own Bearer token per device), show a transparent "thinking / answering" reaction video over the screen, and set the media volume. To pair, Home Assistant sends `POST /ha/pair` and the device asks *Allow / Deny* on its screen; the token is never shown. Settings > *Luna and Home Assistant* holds the reaction switch and *Pair again*.
- **Ring keys (Home Assistant):** with the same token, `POST /ha/key {"key": …}` presses up, down, left, right, center, back, volume_up, volume_down or play_pause (for a Bluetooth ring routed through Home Assistant); nothing else.
- **HyperOS:** `automate/` has an Automate flow that keeps Joint Remote's autostart and background-start app-ops on allow (HyperOS resets them after every install).
- **Accent:** the OK ring follows the accent colour Joint Launcher broadcasts (`com.mau.remote.ACCENT`), orange by default.

## Set up a device

1. Install the APK.
2. To let other devices control this one: Settings > Accessibility > *Joint Remote: let my devices control this one*.
3. On the device doing the controlling, open Joint Remote, tap the device, type the 6-digit code it shows.
   For the TV, a second code appears for the TV remote (6 letters/digits).

Only paired devices can send commands: every request is signed with a secret the two devices agreed on when pairing.

## Build

JDK 17+, Android SDK (platform 35). Modules: `app` (phone, tablet, TV), `wear` (Wear OS 3+), `wear-legacy` (Wear OS 2). The release signing key goes in `local.properties` (git-ignored), the same
`release.storeFile` / `storePassword` / `keyAlias` / `keyPassword` as Joint Launcher.

```
./gradlew testReleaseUnitTest assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Optional in `local.properties`: `hidden.hosts=` a comma-separated list of addresses to leave out of the device list.

## License

MIT, see [LICENSE](LICENSE).
