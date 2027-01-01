# Chapter Chain

An Android app that unlocks the next chapters of your Wuxiaworld novels in the background, for several accounts that are kept apart from each other.

It opens chapter pages in a hidden browser and lets the site's **Auto-Unlock** setting do the unlocking. It never taps an unlock or buy button, and it only moves a novel's saved position forward after the new chapter is confirmed open.

## Before you rely on it

- **Not yet tried on a phone or against the live site.** The rules for reading Wuxiaworld's pages are tested against imitation pages only. Start with one novel and one chapter, then check the result in the account browser.
- **Opening chapters spends Wait-to-Unlock, Keys or Golden Karma**, exactly as opening them by hand would.
- **Wuxiaworld's Terms of Use** allow one account per person and forbid extra accounts used to earn extra rewards. Accounts that break this can be suspended or terminated.

## Install

Needs Android 8.0 or newer and an up-to-date **Android System WebView** (the app says so if yours is too old).

1. Open this repository on GitHub and go to **Actions → Android build**.
2. Open the newest run with a green tick and download **chapter-chain-apk** under *Artifacts*.
3. Unzip it and open the `.apk` on your phone. Android asks you to allow installing from that app.

### Updating without uninstalling

Unless you give the build your own signing key, every build is signed with a new throwaway key. Android then refuses to install it over the old one, and uninstalling removes your accounts and positions.

To avoid that, add two repository secrets under **Settings → Secrets and variables → Actions**, then run the workflow again:

| Secret | Value |
|---|---|
| `SIGNING_KEY` | a PKCS12 keystore holding a key named `chapterchain`, Base64 encoded |
| `SIGNING_PASSWORD` | its password |

To make a keystore yourself:

```sh
keytool -genkeypair -keystore chapterchain.p12 -storetype PKCS12 -alias chapterchain \
  -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Chapter Chain"
base64 -w0 chapterchain.p12      # on macOS: base64 -i chapterchain.p12
```

Keep a copy of the keystore and password somewhere safe, and never commit them.

## First run

1. Check on the Wuxiaworld website that **Auto-Unlock** is on for each account. The app does not change it.
2. **Accounts → Add account**: a name, the email and the password.
3. Tap **Open Interactive Browser** once, sign in and complete any check the site shows.
4. **Dashboard → +** on the account: paste the link of a chapter **that account has already opened**, and set how many chapters to unlock per run (try 1 first).
5. Run that one novel from its menu, then tap its chapter link to see where it ended up.

After that, **Start Update** runs every enabled novel.

## When a run stops

A run stops on the first real problem and remembers where it was. The banner on the dashboard offers:

- **Open Account Browser** to complete a CAPTCHA, Cloudflare check or two-factor code by hand. The app never solves these.
- **Resume Update** to carry on from the failed novel. Finished novels are not run again.
- **Copy Error Log** for the full report (passwords and tokens are removed from it).
- **Discard** to forget the stopped run. A fresh start moves every enabled novel forward again, including ones the stopped run had finished.

A novel with no next chapter is marked **Caught Up** and the run carries on.

## Full Auto-Run

Off by default. When it is on, an update starts 24 hours after the last full one. Allow **exact alarms** and **unrestricted battery** when asked. Some phone makers also have their own "autostart" switch that must be on.

## How a chapter is judged unlocked

All of these must hold, and keep holding for a moment:

- at least three paragraphs and 250 words of chapter text (the word count is a setting), with no loading placeholders;
- the page's article metadata, if present, says it is free to access;
- the site's own data, if found, does not mark it as a teaser;
- no lock, teaser or purchase prompt is on the page.

If paid chapters you have really unlocked are reported as *"the page metadata says it is not fully accessible"*, the metadata rule is too strict for the live site. Change `jsonLd()` in `app/src/main/assets/js/probe.js`.

## Data and backups

- Emails and passwords are encrypted with AES-256-GCM under a key held in the Android Keystore.
- Each account has its own WebView profile, so cookies and sessions never mix.
- Android's cloud backup is switched off for this app.
- **Settings → Export** writes names, novels, positions and settings. It holds no emails, passwords or sessions. Importing leaves Full Auto-Run off, and new accounts stay off until you enter their sign-in.

## Project layout

Sources are in `app/src/main/java/com/chapterchain/app/`.

| Package | Contents |
|---|---|
| `domain` | The run engine, queue rules, settings limits and error reports. Plain Kotlin, unit tested. |
| `data` | Room database, DataStore settings, repositories and backup |
| `security` | Keystore-backed AES-256-GCM |
| `webview` | Profiles, the hidden WebView, sign-in and the chapter checks |
| `runner` | Connects the engine to the database and keeps one run at a time |
| `service` | Foreground service and notifications |
| `scheduler` | 24-hour alarm, boot receiver and fallback worker |
| `ui` | Compose screens |

The script injected into pages is `app/src/main/assets/js/probe.js`.

## Developing

Build with a current Android Studio, or from a terminal with the Android SDK installed:

```sh
./gradlew testDebugUnitTest assembleRelease
```

To test the page script in headless Chromium:

```sh
pip install playwright && playwright install chromium
python tools/probe_test.py
```

When the real site behaves differently from what the script expects, add an imitation page to `tools/probe_test.py` that reproduces it, then fix `probe.js`.

## Choices that differ from the original brief

- The email and password each get their own GCM IV. Reusing one IV for two values would weaken the encryption.
- The wake lock is held for the whole run, so the waits between chapters don't stall with the screen off.
- A stopped run blocks new runs and backup import until you resume or discard it.
- A deleted account's browser profile is removed at once. If it is in use, it is emptied at once and removed at the next app start.
