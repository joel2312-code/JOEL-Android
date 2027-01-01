# JOEL for Android

JOEL is a voice assistant with a galaxy for a face. This is the phone app. It works by itself: you don't need a PC.
If you also run [JOEL on your PC](https://github.com/joel2312-code/JOEL), you can connect the two.

<p>
<img src="docs/home.png" width="24%" alt="Home: the galaxy, the last answer and the ask box">
<img src="docs/menu.png" width="24%" alt="The menu with all eight pages">
<img src="docs/today.png" width="24%" alt="Today: weather, reminders and habits">
<img src="docs/look.png" width="24%" alt="Look: three shapes and thirteen colours">
</p>

## What it does

- **Talk or type.** Tap the galaxy and speak, or type below it. JOEL answers out loud in a British voice.
- **Your choice of AI.** Add a key from any of 20 companies (Google Gemini and Groq have free ones), or your own server.
  With more than one key, he moves on to the next when one runs out.
- **He tells you when it's done.** Leave the app while he works and the answer comes as a notification. So do timers,
  reminders, the end of a focus session, habits still open in the evening and, if you connect one, your PC's reminders.
- **Useful without a key too.** Timers, reminders, notes, habits, weather, sums, the torch, music and opening apps all
  work without any AI.
- **Today:** the weather hour by hour, what's next, your habits and a focus timer.
- **Calendar:** what's in your phone's calendar. JOEL only reads it; new events open in your calendar app for you to save.
- **Notes:** notes, a diary, and the things you asked him to remember.
- **Habits** with streaks.
- **Look:** three shapes (Galaxy, Orbit, Classic) and thirteen colours, the same as on the PC.

He can also get a call, a text, an email or directions ready. He never sends or calls by himself: you tap the last button.

## Connect it to JOEL on your PC (optional)

On the PC, open JOEL and click **More**, then **Phone**. On the phone, open **My PC** and tap **Scan the code**. Both need to be
on the same Wi-Fi. Then the phone can open apps on the PC, control its music, lock it, take a screenshot and switch
JOEL's microphone, voice and camera. Say "on my PC" and the phone passes it on. You can also let the PC answer all your questions;
when it's off, the phone answers by itself.

If the phone has no Google Play services, paste the address under the QR code instead. If the PC gets a new address, the
app finds it again. It asks you to scan again when the PC makes a new key (every 30 days, or on another network).

## Your things stay yours

- Chats, notes, habits, reminders and the diary are kept on the phone and left out of Android backups. Removing the app
  removes them.
- AI keys are encrypted with Android's Keystore. Each one is only ever sent to the company it belongs to.
- What you ask, with the recent chat, what he remembers about you and anything he looks up for you (such as your calendar or notes), goes to the AI
  you chose. Its own privacy rules apply.
- The weather comes from [Open-Meteo](https://open-meteo.com) (only your city is sent), facts from Wikipedia and headlines
  from the BBC, all without an account.
- The PC only answers phones on your own network that have the key from its QR code.

## Widgets

Hold an empty spot on the home screen, choose **Widgets**, and look for JOEL: **Galaxy**, **Today**, **Controls**,
**PC status** and **Panel** (all of it together). They take the colour and shape you chose in the app. Hold one and tap its
settings icon to make it dark, see-through or light. Only PC status and the lock button need a PC.

## Install it on a phone

1. On the phone, download the newest `JOEL-x.y.z.apk` from this repo's **Releases** page.
2. Tap it. Android asks you to allow **Install unknown apps** for your browser. Allow it, then tap **Install**.
   (Play Protect may warn you that it doesn't know the app. Tap **More details › Install anyway**.)
3. Open JOEL and add an AI key, or tap **Look around first**.

It needs Android 8.0 or newer. It asks for the microphone, notifications and the calendar only when you first use them.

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
| `app/src/main/assets/app.js`, `app.css` | The screens |
| `app/src/main/assets/brain.js` | How JOEL thinks on the phone: the AIs, what he can do, reminders, notes, habits |
| `app/src/main/assets/pc.js` | The optional connection to a PC |
| `app/src/main/assets/galaxy.js` | The galaxy, drawn with the same shader as on the PC |
| `app/src/main/java/.../PhoneTools.kt` | What the phone does for him: AI keys, other apps, calendar, torch |
| `app/src/main/java/.../Alarms.kt` | Reminders, timers and the evening word about habits, with the app closed |
| `app/src/main/java/.../Answers.kt` | Finishes an answer after you leave the app, and tells you when it's there |
| `app/src/main/java/.../JoelBridge.kt` | Microphone, voice, and talking to the PC |
| `app/src/main/java/.../Widgets.kt` | The home screen widgets |

`node --test tests/brain.test.js` checks his brain without a phone.

## License

MIT, the same as JOEL. See [LICENSE](LICENSE).
