# JOEL for Android

A phone app for [JOEL](https://github.com/joel2312-code/JOEL), the voice assistant that runs on your PC. It connects
to JOEL over your home Wi-Fi and gives you:

- **The arc reactor.** It's the same reactor as in the HUD, in your theme colour, and it reacts to JOEL's state:
  standing by, listening, thinking and speaking. Focus mode dims it to a slow pulse, just like on the PC.
- **Voice on the phone.** Tap the reactor (or TALK) and speak. The phone hears you, sends it to JOEL, and reads every
  reply aloud in JOEL's own British male voice (made by JOEL on the PC; if that isn't available, the phone's
  built-in British male voice is used). The voice ring around the core follows your voice while you talk. Hold the reactor, or tap
  PC LISTENS, to make JOEL listen through the PC's microphone instead.
- **Chat:** the whole conversation, typed or spoken, with quick buttons.
- **Today:** weather, focus mode (25, 50 or 90 minutes), reminders and timers with live countdowns.
- **Habits:** streak rings. Tap one to log it for today.
- **App dock:** one tap opens YouTube, Twitch, Spotify, Netflix and more on your PC. Tap **EDIT** on the Remote
  screen to add, remove or reorder apps, or add your own (any app on the PC or a website, or anything you'd say
  to JOEL). The dock is saved on the phone.
- **Neural:** the neural activity graph from the HUD, with all its settings, shared with the PC and the Neural widget.
- **Remote:** media keys, lock, screenshot, briefing, stop talking, mini HUD, desk clock, and the PC's microphone,
  voice and camera switches.

It talks to JOEL's phone companion (`companion.py`, the same one the phone web page uses), so **nothing needs
installing on the PC** beyond JOEL itself, and the same safety rules apply. The PC only answers devices on your own
network that have the key from the QR code, and anything risky still asks for your approval on the PC. The app
keeps the key in its private storage (excluded from Android backups) and only sends it to the PC address from the
QR code.

## Widgets

Hold an empty spot on the home screen, choose **Widgets**, and look for JOEL. There are six, and you can add each
one as often as you like:

| Widget | What it shows |
|---|---|
| **Reactor** | The arc reactor and JOEL's status |
| **Today** | The weather and your next reminders |
| **Controls** | Play / pause, next, lock the PC, focus mode and talk |
| **PC status** | Whether the PC is on, its CPU and battery |
| **Neural** | JOEL's neural graph: the parts of JOEL used lately glow, and sparks run to them |
| **Panel** | All of it together |

Every widget can be resized and has its own settings (hold it, then tap the pencil or settings icon): dark, see-through or light, what
a tap on the reactor does, and the city for the weather.

The reactor's rings turn (Android 12 and newer) and the neural graph sparks; you can switch that off in the widget's settings.

**The neural graph has one look everywhere.** Change its layout, colours, nodes and more on the app's **Neural** screen:
the widget and JOEL's HUD on the PC follow, and changes in the HUD come back to the phone. If the PC is off, it gets
your changes the next time the app reaches it. (The PC needs a JOEL version that knows about this.)

**They keep working when the PC is off.** The weather then comes straight from [Open-Meteo](https://open-meteo.com)
(only your city is sent), reminders are the last ones JOEL sent, the battery is the phone's, and play / next control
the music on the phone. Focus switches the phone's own Do Not Disturb (Android asks you to allow that once). In the app,
JOEL can still tell you the weather, time, date, reminders and battery. Locking the PC and everything else needs the PC. Android refreshes
widgets about every 30 minutes; tap Today or PC status to refresh them now.

## Install it on a phone

1. On the phone, download the newest `JOEL-x.y.z.apk` from this repo's **Releases** page.
2. Tap it. Android asks you to allow **Install unknown apps** for your browser. Allow it, then tap **Install**.
   (Play Protect may warn you that it doesn't know the app. Tap **More details › Install anyway**.)
3. Start JOEL on your PC and click **Show QR** in the HUD.
4. Open JOEL on the phone, tap **Scan QR code** and point it at the screen. On many phones the normal camera works
   too: the code is a `joel://` link, so it opens this app and never a web page. If the phone has no Google Play
   services, paste the address under the QR code instead.

The phone has to be on the same Wi-Fi as the PC. After you've paired once, JOEL turns phone access on by itself
whenever he starts on that network, so the app just connects (`COMPANION_AUTOSTART` in JOEL's config.py). If the
PC gets a new address on your Wi-Fi, the app finds it again by itself. On a different network, click **Show QR**.
You only need to scan again when the app tells you the key changed. That happens every 30 days, or when you
show the QR code on a different network.

## Build it yourself

### On GitHub (no software needed)

The workflow in `.github/workflows/build.yml` builds the APK on GitHub's computers:

- **Every push** builds an APK. Open the repo's **Actions** tab, click the run, and download it under **Artifacts**.
- **To publish a version for everyone:** create a tag that starts with `v`, for example in a terminal in this
  folder:

  ```
  git tag v1.0.0
  git push origin v1.0.0
  ```

  A few minutes later the APK is on the **Releases** page with install instructions.

### In Android Studio

1. Install [Android Studio](https://developer.android.com/studio).
2. **File › Open** and choose this folder. Let it finish syncing; the first time it downloads what it needs.
3. **Build › Build App Bundle(s) / APK(s) › Build APK(s)**. Click **locate** in the message that appears.
   The APK is `app/build/outputs/apk/debug/app-debug.apk`.
4. Or plug in your phone with USB debugging on and press the green ▶ Run button.

## Signing (do this once before you share it)

Android only installs an update if it's signed with the same key as the version already on the phone. Without your
own key, every GitHub build gets a new throwaway key, and people would have to uninstall JOEL before each update.

1. Double-click `scripts/make_android_key.bat` (it needs Android Studio installed, which includes `keytool`).
   It makes `joel-release.jks` in your user folder and tells you the next step.
2. On GitHub, open this repo › **Settings › Secrets and variables › Actions › New repository secret**, and add:

   | Secret | Value |
   |---|---|
   | `ANDROID_KEYSTORE_BASE64` | the text in `joel-release.base64.txt` (the script opens it) |
   | `ANDROID_KEYSTORE_PASSWORD` | the password you chose |
   | `ANDROID_KEY_ALIAS` | `joel` |
   | `ANDROID_KEY_PASSWORD` | the same password |

3. Delete `joel-release.base64.txt`. Keep `joel-release.jks` and the password safe, and never put them in this
   folder or on GitHub. If you lose them, everyone has to uninstall the app before they can install the next
   version.

## How it's made

| File | What it does |
|---|---|
| `app/src/main/assets/index.html` | The whole interface: the reactor (same drawing code as JOEL's `hud_web/index.html`), chat, today, habits, remote, pairing and settings. Edit it like any web page. |
| `app/src/main/java/.../MainActivity.kt` | One full-screen WebView that shows the page, draws behind the system bars, and handles the back button. |
| `app/src/main/java/.../JoelBridge.kt` | What the page can ask the phone to do: talk to the PC (always with the key, only to the paired address), scan the QR code, use the microphone and speech recognition, speak, and vibrate. |
| `app/src/main/res/` | App icon (JOEL's ring-and-dot logo), theme, and the network setting that allows plain HTTP to the PC on your home network. |

The app needs Android 8.0 or newer. It asks for the microphone only the first time you tap TALK. The QR scanner
is Google's, so the app never needs camera permission.

## License

MIT, the same as JOEL. See [LICENSE](LICENSE).
