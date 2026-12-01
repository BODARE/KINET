# Trustlink (version 0.4 – Internet + Camera)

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

## Step 1 (once): start the free internet server on Render
Needed only for joining from different networks. Same-Wi-Fi meetings work without it.
1. Go to **render.com** → sign up with your **GitHub** account (free plan).
2. **New → Blueprint** → choose this repository → **Apply**. Render reads `render.yaml` and builds the
   `Dockerfile` (about 3–5 minutes).
3. Open the new **trustlink-relay** service and copy its address, e.g. `https://trustlink-relay.onrender.com`.
   Opening it in a browser should show "Trustlink relay is running".
4. In the apps, paste this address into **Internet server** once. It is remembered.

Free-plan notes: the server sleeps after 15 minutes without use and takes up to a minute to wake up, so the
first person to connect may wait. The free plan includes limited monthly bandwidth: fine for testing, not for
large classes. For real use, move the same Dockerfile to a paid plan or your own server.

## Step 2: get the apps
After any change, the **Actions** tab builds both apps. Open **Releases** → newest build:
- **Trustlink.apk**: install on Android phones (uninstall the old version first).
- **Trustlink-Windows.zip**: unzip → open the **Trustlink** folder → run **Trustlink.exe**
  ("Windows protected your PC" → **More info → Run anyway**; allow network access if asked).

## How to run a meeting
1. Host: tick **"Let people join from any network"** → **Host a meeting**. Share the **code**.
2. Others: **Join a meeting** → type the **code** (leave the address empty) → **Join**.
   On the same Wi-Fi you can instead type the host's address for a faster direct connection.
3. Use **Mic**, **Camera** (phones), **Share screen**. Tap any tile to see it big.
4. To help a computer: open its screen → **Request control** → its owner clicks **Allow**.

## Limits of version 0.4
- Windows cannot send its camera yet (it can see everyone else's).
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
