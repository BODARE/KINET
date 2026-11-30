# Kinet Test (version 0.1)

A mobile screen-sharing app for testing: one phone shares its screen, the other phone watches live
and can show a pointer dot. Private by design: encrypted, phone-to-phone, nothing stored, no servers.

---

## Get the app on your phone (no coding needed)

You need a laptop or computer once, and a free GitHub account.

1. **Make a GitHub account** at github.com (free).
2. Click **+** (top right) → **New repository**. Name it `kinet-test`. Choose **Private**. Click **Create repository**.
3. On the new page, click **uploading an existing file**.
4. Unzip `KinetTest.zip` on your computer. Open the `KinetTest` folder, select **everything inside it**
   (including the `.github` folder) and drag it into the GitHub page. Click **Commit changes**.
   - On a Mac, press **Cmd + Shift + .** in Finder to see the hidden `.github` folder.
5. Click the **Actions** tab. You will see "Build Kinet Test app" running (yellow dot).
   Wait about 5–10 minutes for a green tick.
   - If no build appears, the `.github` folder was not uploaded. See "If the build does not start" below.
6. On the repository's main page, click **Releases** (right side) → open the newest build →
   download **Kinet-Test.apk**. To do it straight from your phone, open the same page in your phone's
   browser (log in to GitHub first, because the repository is private).
7. On the phone, tap the downloaded file → allow **Install unknown apps** for your browser when asked → **Install**.
8. Install it on **two phones**.

Every time you upload a change, GitHub builds a new version automatically.
To install a new build, **uninstall the old Kinet Test first** (each build is signed with a new test key).

### If the build does not start
Go to the **Actions** tab → **set up a workflow yourself** → delete everything in the editor →
paste the contents of `.github/workflows/build.yml` → **Commit changes**.

---

## How to test

1. Connect both phones to the **same Wi-Fi**, or turn on **Phone A's hotspot** and join it from Phone B.
   (Hotspot works anywhere, even with no internet.)
2. **Phone A** (the one that needs help): open Kinet → **Share my screen** → note the **phone address**
   and **session code** → **Start sharing** → Android asks "Start now?" → tap **Start now**.
3. **Phone B** (the helper): open Kinet → **View another phone** → type the address and the code → **Connect**.
4. Phone B now sees Phone A's screen live. Tap on the picture to show a teal pointer dot on Phone A
   (Phone A must first tap **Allow the helper's pointer** once).
5. Stop at any time from the notification or the app. The next session gets a new code.

### What to check while testing
- Does it connect the first time? How long does it take?
- Is the picture smooth enough on your Wi-Fi?
- Do banking/UPI apps show black (they should)?
- Can a parent follow the steps without help?

---

## Privacy (summary)
- Only the live screen picture is sent, and only while sharing.
- It goes **directly to the one phone with the code**, encrypted with AES-GCM. No Kinet server, no internet.
- Nothing is saved: no recordings, logs, accounts, analytics, ads or trackers.
- No access to files, photos, contacts, SMS/OTP, location, camera or microphone.

Full policy: `PRIVACY_POLICY.md` (also inside the app).

---

## Limits of version 0.1
- Android 8.0 or newer only.
- Same Wi-Fi or hotspot only. Connecting over the internet (4G to 4G) needs a relay server: planned for v0.2.
- View + pointer only. Full remote tap/control needs Android's Accessibility permission and Google Play review: planned later.
- One viewer at a time.

## Technical notes
- Plain Java, Android SDK only, no third-party libraries. `minSdk 26`, `targetSdk 34`.
- Screen: MediaProjection → ImageReader → JPEG (half resolution, ~9 fps).
- Network: TCP port 47800, length-prefixed messages, each sealed with AES-GCM; key = PBKDF2(session code).
- Build: GitHub Actions (`.github/workflows/build.yml`) builds a debug APK and attaches it to a Release.
