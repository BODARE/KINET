# Trustlink (version 0.3 – Meetings)

Private screen sharing, meetings and remote help for **Android phones and Windows computers**.
Everything is encrypted with a one-time code and goes directly between devices on your Wi-Fi.
There is no Trustlink server.

## What it can do
| Feature | Android app | Windows app |
|---|---|---|
| Host or join a **meeting** (many devices in one room) | Yes | Yes |
| **See everyone's screens** in a grid (dashboard) | Yes | Yes |
| **Share my screen** with the room | Yes | Yes |
| **Voice** (mic on/off) | Yes | Yes |
| **Control a Windows computer** after its owner clicks Allow | Tap to click | Full mouse + keyboard |
| **Be controlled** by someone you allow | No (phones are never controlled) | Yes, with a red Stop bar |
| One device controlling **several computers** at once | Yes | Yes |
| One-to-one help and Classroom mode (from v0.1/v0.2) | Yes | – |

## Get the apps
After you upload changes to GitHub, the **Actions** tab builds both apps (about 5–10 minutes).
Then open **Releases** → newest build:
- **Trustlink.apk**: install on Android phones (uninstall the old version first).
- **Trustlink-Windows.zip**: download on a Windows PC → right-click → **Extract All** → open the **Trustlink** folder → double-click **Trustlink.exe**.
  - Windows may show "Windows protected your PC". Click **More info → Run anyway** (the app is not yet code-signed).
  - Windows Firewall may ask about network access. Click **Allow** for private networks so other devices can join.

## How to run a meeting
1. Put all devices on the **same Wi-Fi router** (a phone hotspot allows only about 10 devices).
2. One device clicks **Host a meeting**. It shows an **address** and a **room code**.
3. Everyone else: **Join a meeting** → type the address and code.
4. Click **Share screen** to show your screen, **Mic** to talk. Click any screen to see it big.
5. To help a computer: open its screen → **Request control**. Its owner clicks **Allow**. You can control several computers at once.
6. The owner can stop control at any time with the red **Stop control** bar.

## Limits of version 0.3
- Same Wi-Fi only. Joining over 4G/internet needs a relay server (planned).
- No camera video yet (planned). Voice + screens only.
- Up to 50 people per meeting. With many people, screens update 2–3 times a second.
- Windows: the main screen is shared (not extra monitors). Use headphones to avoid echo.
- College Wi-Fi that blocks device-to-device traffic ("client isolation") will not work.

## Privacy
See `PRIVACY_POLICY.md` (also inside the app). In short: nothing is recorded or stored, no accounts,
no ads, no tracking; voice only while Mic is on; computers can be controlled only after Allow.

## Technical notes
- Plain Java. Android: SDK only, no libraries (`minSdk 26`, `targetSdk 34`). Windows: Java Swing, packaged with
  `jpackage` into a folder with its own Java runtime (no install needed).
- Meetings: one device runs a hub (TCP port 47810); all messages AES-GCM sealed with a key derived from the room code.
- Files are kept flat in the repository; the workflow (`.github/workflows/main.yml`) sorts them into folders and
  builds the Android APK and the Windows app, then attaches both to a Release.
