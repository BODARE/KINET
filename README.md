# Trustlink (version 0.5 – Join with a link)

Private screen sharing, camera, meetings and remote help for **Android phones and Windows computers**,
on the same Wi-Fi **or from any network** (4G, other Wi-Fi). Everything is encrypted with a one-time room code.

## What it can do
| Feature | Android app | Windows app |
|---|---|---|
| Host or join a **meeting** (up to 50 devices) | Yes | Yes |
| Join from **any network** with just the code (via the internet server) | Yes | Yes |
| **See everyone's screens and cameras** in a grid | Yes | Yes |
| **Share my screen** | Yes | Yes |
| **Share my camera** | Yes (front camera) | Not yet (planned) |
| **Voice** (mic on/off) | Yes | Yes |
| **Control a Windows computer** after its owner clicks Allow | Tap to click | Full mouse + keyboard |
| **Be controlled** by someone you allow | No (phones are never controlled) | Yes, with a red Stop bar |

## Step 1 (once): start the free Trustlink server on Render
1. Go to **render.com** → sign up with your **GitHub** account (free plan).
2. **New → Blueprint** → choose this repository → **Apply** (builds in about 3–5 minutes).
3. The service is named **trustlink-relay**, so its address should be `https://trustlink-relay.onrender.com`,
   which is already built into the apps: nobody has to type it. Open it in a browser: it should say
   "Trustlink relay is running". (If Render gives a different address, put it in `Room.DEFAULT_SERVER`.)

Free-plan notes: the server sleeps after 15 minutes without use and takes up to a minute to wake up.
The free plan has limited monthly data: fine for testing, not for large classes.

## Step 2: get the apps
Open **Releases** → newest build:
- **Trustlink.apk** for Android (uninstall the old version first).
- **Trustlink-Windows.zip** → unzip → **Trustlink.exe**.

## How to use
Works on **mobile data or any Wi-Fi**: no IP address and no Wi-Fi setup needed.
1. **Create meeting** → the app makes a **meeting link** and a **code**. On a phone the share menu opens so
   you can send the link on WhatsApp, SMS or email. On a PC click **Copy invite link**.
2. **Joining on a phone:** tap the link → **Open in Trustlink app** → you join automatically.
   Or open Trustlink → **Meetings** → paste the link or type the code → **Join meeting**.
3. **Joining on a PC:** open Trustlink → paste the link or type the code → **Join meeting**.
4. In the meeting: **Mic**, **Camera** (phones), **Share screen**, tap a tile to see it big,
   **Request control** for a PC (its owner must click **Allow**).

## Limits of version 0.5
- An internet connection (mobile data or Wi-Fi) is needed on every device.
- Windows cannot send its camera yet (it can see everyone else's).
- Invite links open the app on Android; on Windows, paste the link into Join.
- Over the internet, everything passes through the server, so speed depends on the server and your connection.
- Up to 50 people per meeting; with many people, pictures update 2–3 times a second.

## Privacy
See `PRIVACY_POLICY.md` (also inside the app). The internet server only passes along locked data and never
sees the room code; nothing is recorded or stored; mic and camera only while you turn them on; computers can
be controlled only after Allow.

## Technical notes
- Plain Java, no third-party libraries. Android: `minSdk 26`, `targetSdk 34`. Windows: Java Swing packaged with
  `jpackage`. Server: `TrustlinkRelay.java` (WebSocket, `Dockerfile` + `render.yaml`).
- Meetings: one device runs the hub; members connect directly (TCP 47810) or through the relay (WebSocket).
  All meeting messages are AES-GCM sealed with a key derived from the room code; the relay sees only a PBKDF2
  room id and sealed bytes.
- Files are kept flat in the repository; the workflow sorts them into folders and builds the APK and the
  Windows app, then attaches both to a Release.
