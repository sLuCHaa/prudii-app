<picture>
  <source media="(prefers-color-scheme: dark)" srcset="screenshots/banner-dark.png" />
  <img src="screenshots/banner-light.png" alt="Prudii Mail — private, tracker-blocking email for Windows, macOS, Linux and Android" width="100%" />
</picture>

<p align="center"><sub>No cloud · no telemetry · free for individuals</sub></p>

<p align="center">
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest"><img src="https://img.shields.io/badge/Windows-.exe%20%C2%B7%20.msi-b85b39?style=for-the-badge&logo=data%3Aimage%2Fsvg%2Bxml%3Bbase64%2CPHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCIgZmlsbD0id2hpdGUiPjxwYXRoIGQ9Ik0wIDMuNCA5LjggMnY5LjVIMHptMTAuOS0xLjZMMjQgMHYxMS40SDEwLjl6TTAgMTIuNmg5LjhWMjJMMCAyMC42em0xMC45IDBIMjRWMjRsLTEzLjEtMS44eiIvPjwvc3ZnPg%3D%3D" alt="Download for Windows" /></a>
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest"><img src="https://img.shields.io/badge/macOS-.dmg-b85b39?style=for-the-badge&logo=apple&logoColor=white" alt="Download for macOS" /></a>
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest"><img src="https://img.shields.io/badge/Linux-.deb%20%C2%B7%20.rpm%20%C2%B7%20.AppImage-b85b39?style=for-the-badge&logo=linux&logoColor=white" alt="Download for Linux" /></a>
  <a href="https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk"><img src="https://img.shields.io/badge/Android-.apk-b85b39?style=for-the-badge&logo=android&logoColor=white" alt="Download for Android" /></a>
</p>

<p align="center">
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest"><img src="https://img.shields.io/github/v/release/sLuCHaa/prudii-app?label=release&color=6336e5&style=flat-square" alt="Latest release" /></a>
  <a href="https://github.com/sLuCHaa/prudii-app/releases"><img src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2FsLuCHaa%2Fprudii-app%2Fbadges%2Fdownloads.json&style=flat-square" alt="Downloads" /></a>
  <img src="https://img.shields.io/badge/license-source--available-6336e5?style=flat-square" alt="License" />
  <a href="https://github.com/sponsors/sLuCHaa"><img src="https://img.shields.io/badge/Sponsor-%E2%9D%A4-db61a2?logo=githubsponsors&logoColor=white&style=flat-square" alt="Sponsor" /></a>
</p>

<p align="center">
  <a href="https://prudii.com">Website</a> ·
  <a href="https://prudii.com/#download">Download</a> ·
  <a href="#-desktop-and-android">Android</a> ·
  <a href="#%EF%B8%8F-build-it-yourself">Build it yourself</a>
</p>

<p align="center">
  <img src="screenshots/app.png" alt="Prudii Mail — one inbox across Gmail, Outlook and IMAP" width="880" />
</p>

<p align="center"><em>“I looked at every email client on Windows. They all sucked. So I built my own.”</em></p>

## ✨ Why Prudii

<table>
  <tr>
    <td width="50%" valign="top">🛡️ <strong>Tracker blocker, on by default</strong><br />Strips tracking pixels, hidden images and 50+ known tracker domains — senders can’t tell when you opened their mail. Images a mail needs come back with one click.</td>
    <td width="50%" valign="top">🔒 <strong>Everything local</strong><br />Your mail lives on your machine. No server ever sees it, no telemetry, no proxy in the middle.</td>
  </tr>
  <tr>
    <td valign="top">📥 <strong>All your accounts, one inbox</strong><br />Gmail, Outlook / Microsoft 365, iCloud, Fastmail, GMX, WEB.DE, ProtonMail (via Bridge), IMAP/SMTP and POP3 (inbox only).</td>
    <td valign="top">⚡ <strong>Native &amp; fast</strong><br />Rust + Tauri, not Electron. Starts in seconds, sips memory.</td>
  </tr>
  <tr>
    <td valign="top">🎣 <strong>Scam warning</strong><br />Explains why a mail looks like phishing: mismatched names, failed SPF/DKIM/DMARC, lookalike domains, misleading links.</td>
    <td valign="top">🗂️ <strong>Mail that sorts itself</strong><br />Categories like Personal or Newsletters, worked out on your computer — each one tells you why.</td>
  </tr>
  <tr>
    <td valign="top">🤖 <strong>Local AI, optional</strong><br />Summaries and reply suggestions via Ollama on <em>your</em> machine. No API keys, nothing leaves your network.</td>
    <td valign="top">📅 <strong>Calendar &amp; tasks</strong><br />Month, week, day and agenda views, reminders, webcal subscriptions, due tasks next to your events.</td>
  </tr>
</table>

<details>
<summary><strong>Everything else</strong> — search, inbox check, writing, languages, backups</summary>

- 🔑 **Passwords and sign-in tokens encrypted at rest** — Windows DPAPI, or a key in the macOS Keychain / Linux Secret Service. Without a Secret Service on Linux they’re protected by file permissions only, and Prudii tells you so.
- 🔍 **Full-text search** across every account, from a local index that works offline. For Gmail and Outlook, Prudii also asks their own search.
- 🧹 **Inbox check & real unsubscribe** — see which newsletters you hardly read and which trackers were blocked; unsubscribing tries every way and checks that nothing else arrives.
- 🗑️ **Spam and Trash** show what’s left in them, with a button to empty them.
- ✍️ **Writing mail** — high-priority send, a signature library shared across accounts, and an optional docked compose panel.
- 🌍 English, Deutsch, Español, Français, Português, Русский, 中文
- 🌗 dark & light · 🔄 signed auto-updates · 💾 ZIP backup & restore · 📤 export as readable pages and original `.eml` files

</details>

<table>
  <tr>
    <td align="center"><img src="screenshots/compose.png" alt="Composing a message in Prudii Mail" width="540" /></td>
    <td align="center"><img src="screenshots/android.png" alt="Prudii Mail on Android" width="270" /></td>
  </tr>
</table>

## 📱 Desktop and Android

The Android app is a separate native app (Kotlin, Jetpack Compose) for phones and tablets, Android 10 or newer. Same promise: your mail goes straight between your device and your provider.

| | Desktop | Android |
|:--|:--:|:--:|
| Gmail, Outlook / Microsoft 365, IMAP/SMTP, POP3 | ✅ | ✅ |
| Tracker blocker & scam warning | ✅ | ✅ |
| Passwords and tokens encrypted | ✅ | ✅ Android Keystore |
| Local full-text search, signatures, dark & light, 7 languages | ✅ | ✅ |
| Calendar & tasks · local AI · Team plan | ✅ | — |
| Import a desktop backup | — | ✅ |
| Updates | signed, installed on your click | checked daily, installed on your tap |

On Android, IMAP, Gmail and Outlook can keep a standing connection for near-instant delivery (where a server doesn’t offer it, they fall back to polling); POP3 can’t push at all and is polled. Google and Microsoft sign-ins aren’t part of a backup, so those accounts ask you to sign in again after the import.

Install notes for Android, including the Samsung Auto Blocker: [docs/android/installieren.md](docs/android/installieren.md) (German and English).

## ⬇️ Download

| Windows | macOS | Linux | Android |
|:--:|:--:|:--:|:--:|
| `.exe` · `.msi` | `.dmg` — Apple Silicon **&** Intel | `.deb` · `.rpm` · `.AppImage` | [`.apk`](https://github.com/sLuCHaa/prudii-app/releases/download/android-stable/prudii-mail-android.apk) — Android 10+ |

Installers are **signed & notarized**, updates are signed too, and it’s free. Every release is on the [Releases](https://github.com/sLuCHaa/prudii-app/releases) page.

> [!NOTE]
> **It’s a hobby project.** I build this in my spare time, on energy drinks and good vibes. Everything for individuals is free — any number of accounts, snooze, templates, rules and local AI. The only paid plan is **Team**, for organizations. If you like it, [sponsor me](https://github.com/sponsors/sLuCHaa).

## 🔐 I don’t want your data

There’s no server for your mail, on desktop or on Android. The only thing that ever talks to `prudii.com` is the license check for the Team plan — and even then your emails never leave your machine.

## 🛠️ Build it yourself

<details>
<summary>Desktop — Node.js 22, pnpm 12, Rust (stable), Tauri 2 prerequisites</summary>

```bash
pnpm install
pnpm tauri dev      # dev mode (Vite + Rust backend)
pnpm tauri build    # production build / installer
pnpm bump 1.2.3     # sync the version across package.json, Cargo.toml, tauri.conf.json
```

The Gmail OAuth secret isn’t in this repo. It’s injected at compile time from `PRUDII_GOOGLE_CLIENT_SECRET`. Builds without it still compile — Gmail sign-in just won’t work.

</details>

<details>
<summary>Android — JDK 21, Android SDK</summary>

```bash
cd android
./gradlew assembleDebug                               # debug APK
./gradlew testDebugUnitTest lintDebug assembleDebug   # what CI runs
```

</details>

<details>
<summary>Under the hood</summary>

- **Frontend** — React 19, TypeScript, Vite, Tailwind CSS 4, Zustand, TanStack Query, TipTap, i18next
- **Backend** — Rust, Tauri 2, SQLite + FTS5, Tokio, Lettre (SMTP), mail-parser
- **Android** — Kotlin, Jetpack Compose, Room, WorkManager, Angus Mail, OkHttp, MSAL
- **Updates** — cryptographically signed via the Tauri updater, published straight from GitHub Releases

</details>

## 📄 License

The source is public so you can confirm it does exactly what I say. It’s **not** open source: look and build it for yourself, but no redistribution, no commercial use, and no ripping out the license check. Full terms in [LICENSE](LICENSE).

<p align="center"><sub><em>Prudii</em> is Mando’a for <em>shadow</em>. Just you and your inbox, in the shadows.</sub></p>
