# CallRec

Minimal, offline, local-only cellular call recorder for Android 15 (target device: **Realme 11**, Realme UI 6; works on any Android 13–15 device).

- **No `INTERNET` permission** — structurally incapable of network access.
- **No third-party runtime libraries** — pure Kotlin stdlib + Android framework.
- **Encrypted at rest by default** — AES-256-GCM with a per-app 256-bit key wrapped by an Android Keystore RSA-2048 OAEP key.
- **Zero idle drain** — nothing runs when no call is active (except an optional daily idle `JobScheduler` auto-delete sweep if enabled).

---

## Install

1. Transfer `app/build/outputs/apk/release/app-release.apk` to your phone (or install over USB with `adb install app/build/outputs/apk/release/app-release.apk`).
2. Allow installing from unknown sources when prompted.
3. Open **CallRec** and walk through the 4-step onboarding.

To build from source:

```bash
./gradlew assembleDebug
./gradlew assembleRelease
./gradlew testDebugUnitTest
```

### GitHub Actions Release (`v1.0.0`)

The workflow at [`.github/workflows/release.yml`](.github/workflows/release.yml) runs unit tests, verifies APK size (`<= 2 MB`), verifies no `INTERNET` permission, checks `apksigner`, and publishes a signed release APK (`CallRec-v1.0.0.apk` + `.sha256`):

- **Automatic on tag push:** `git tag v1.0.0 && git push origin v1.0.0`
- **Manual run:** GitHub Actions → **Build & Signed Release** → **Run workflow** (defaults to `1.0.0`)
- **Recommended repository secrets** (so CI signs with your persistent release key instead of an ephemeral CI keystore):
  - `SIGNING_KEYSTORE_BASE64`: `base64 -w 0 callrec-release.jks`
  - `CALLREC_STORE_PASS`: keystore password
  - `CALLREC_KEY_ALIAS`: key alias (`callrec`)
  - `CALLREC_KEY_PASS`: key password

---

## Realme Device Setup (Autostart + Battery Saver)

Realme UI aggressively restricts background execution and service starts on non-default apps. Complete both steps on your Realme 11 so incoming and outgoing calls are never missed:

1. **Allow background activity & auto-launch:**
   - Open **Settings → Apps → App management → CallRec → Battery usage**
   - Enable **Allow background activity**
   - Enable **Allow auto-launch** (or **Auto-start** in Phone Manager / App management)
2. **Exempt from Battery optimization / Battery saver:**
   - Open **Settings → Battery → More battery settings → Optimize battery use → CallRec → Don't optimize** (also reachable directly from Step 4 of CallRec onboarding or **Settings → Realme / OEM background setup**).

After enabling these, reboot the phone once and confirm CallRec continues recording the next call without opening the app manually.

---

## Permissions

CallRec declares only the 8 permissions strictly required for recording and local playback/metadata:

| Permission | Purpose |
|---|---|
| `RECORD_AUDIO` | Capture call audio from the microphone (`VOICE_COMMUNICATION`). |
| `READ_PHONE_STATE` | Detect call ringing/active/idle state via `TelephonyCallback`, `PHONE_STATE`, and `TelecomManager.showInCallScreen`. |
| `READ_CALL_LOG` | Best-effort lookup of caller number and cached contact name after the call ends. |
| `POST_NOTIFICATIONS` | Show the required active-recording red-dot notification and storage/permission alerts. |
| `FOREGROUND_SERVICE` | Run the recording foreground service while a call is active. |
| `FOREGROUND_SERVICE_MICROPHONE` | Declare `microphone` foreground service type (Android 14/15 requirement). |
| `SYSTEM_ALERT_WINDOW` *(optional)* | Display the floating **"Tap Speaker for both voices"** overlay chip during calls when speaker is off. |
| `RECEIVE_BOOT_COMPLETED` | Re-register the telephony callback and run a pending auto-delete sweep after reboot. |

Explicitly absent: `INTERNET`, location, Bluetooth, `WRITE_EXTERNAL_STORAGE`, `READ_MEDIA_AUDIO`, `SCHEDULE_EXACT_ALARM`.

---

## The Speaker Habit

Because normal (non-privileged) Android 15 apps cannot tap `VOICE_CALL` / `CAPTURE_AUDIO_OUTPUT`, CallRec captures both sides through the microphone while the call is on **speaker**:

- Tap **Speaker** in your dialer once a call connects.
- If speaker is off, CallRec shows a **"Tap to enable speaker"** action in the active recording notification (and an optional floating chip if overlay permission is granted).
- If you keep the call on the earpiece or Bluetooth, your own voice is still recorded and the row is flagged `MIC` (`speaker=false`).

---

## Usage

- **Tap** a recording row to play it in the inline player (decrypted temporarily if encrypted).
- **Long-press** a recording row for **Play**, **Share** (decrypts to a temporary `.m4a` and removes the temp file after sharing), **Share encrypted (.enc)**, **Rename**, or **Delete**.
- **Settings** (gear icon):
  - **Encrypt recordings at rest** (default **ON**)
  - **Speaker prompt during calls** (default **ON**)
  - **Include number in filename** (default **OFF**)
  - **Auto-delete old recordings** (default **OFF**; optional 7 / 30 / 90 days)
  - **Export decrypted archive** (creates a `.zip` of decrypted `.m4a` files for backup before uninstalling or clearing app data)
  - **Delete all recordings**

---

## Known Limitations

1. **Speaker required for two-leg capture.** Earpiece-only or Bluetooth calls record the local voice clearly and the remote voice weakly or not at all.
2. **Green microphone indicator visible** in the Android status bar while recording (platform-enforced by Android 15).
3. **Cellular calls only.** VoIP apps (WhatsApp, Zoom, etc.) are not tracked automatically in v1.
4. **Missing caller number on some rows** if the carrier or call log withholds the number.
5. **OEM dialers with built-in recording** (for example, some Samsung or OEM dialers) may record simultaneously if their built-in recorder is enabled.
6. **Uninstall / clear-data erases Keystore keys.** Uninstalling CallRec or clearing its app data permanently destroys the Keystore wrapping key, making any remaining `.enc` files unreadable. Use **Export decrypted archive** beforehand.

---

## Legal Note

CallRec is designed for personal, on-device recording by the device owner with visible on-device indicators (persistent notification and Android's microphone dot). In India, call recording by a participant on their own device generally falls under one-party consent framing, though admissibility and privacy rules can vary depending on context and state/sectoral regulations. **Check local laws before relying on call recordings as evidence or sharing them with third parties.**
