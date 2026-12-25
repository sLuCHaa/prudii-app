<p align="center">
  <img src="src/assets/logo.webp" alt="Prudii Mail" width="96" />
</p>

<h1 align="center">Prudii Mail</h1>

<p align="center">
  <strong>Private, tracker-blocking email — native, fast, and entirely yours.</strong>
</p>

<p align="center">
  <a href="https://prudii.com">Website</a>
  ·
  <a href="https://prudii.com/#download">Download</a>
  ·
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest">Latest release</a>
</p>

<p align="center">
  <a href="https://github.com/sLuCHaa/prudii-app/releases/latest"><img src="https://img.shields.io/github/v/release/sLuCHaa/prudii-app?label=download&color=1a7fd6" alt="Latest release" /></a>
  <a href="https://github.com/sLuCHaa/prudii-app/releases"><img src="https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2FsLuCHaa%2Fprudii-app%2Fbadges%2Fdownloads.json" alt="Downloads" /></a>
  <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-555" alt="Platforms" />
  <img src="https://img.shields.io/badge/built%20with-Rust%20%2B%20Tauri%20%2B%20React-1a7fd6" alt="Built with" />
  <img src="https://img.shields.io/badge/license-source--available-orange" alt="License" />
  <a href="https://github.com/sponsors/sLuCHaa"><img src="https://img.shields.io/badge/Sponsor-%E2%9D%A4-db61a2?logo=githubsponsors&logoColor=white" alt="Sponsor" /></a>
</p>

<p align="center">
  <img src="screenshots/app.png" alt="Prudii Mail — one inbox across Gmail, Outlook and IMAP" width="880" />
</p>

---

> // I looked at every email client on Windows. They all sucked. So I built my own.

**Prudii keeps your mail where it belongs — on your machine.** No cloud, no telemetry, no trackers watching you read. Just you and your inbox.

## ✨ Why Prudii

- 🛡️ **Tracker blocker, on by default** — detects and strips tracking pixels, hidden images, and **50+ known tracker domains**, so senders can't tell when (or whether) you opened their mail. A mail that looks broken without its images gets them back with one click; the invisible pixels stay blocked.
- 🔒 **Everything local** — your emails live on your machine, not in someone's cloud. No server ever sees them.
- 🔑 **Passwords and sign-in tokens encrypted at rest** — sealed with Windows DPAPI, or with a key kept in the macOS Keychain / Linux Secret Service. Without a Secret Service on Linux they're protected by file permissions only, and Prudii tells you so.
- 📥 **All your accounts, one inbox** — Gmail, Outlook / Microsoft 365, iCloud, Fastmail, GMX, WEB.DE, ProtonMail (via Bridge), any IMAP/SMTP, and POP3 (inbox only).
- ⚡ **Native & fast** — Rust + Tauri, not Electron. Starts in seconds, sips memory.
- 🤖 **Local AI (optional)** — summaries and reply suggestions via [Ollama](https://ollama.com) on *your* machine. No cloud, no API keys, nothing leaves your network.
- 🔍 **Full-text search** — across every account, from a local index that works offline. For Gmail and Outlook, Prudii also asks their own search, so words in mails you never opened are found too, without downloading anything.
- 🗂️ **Mail that sorts itself** — new mail lands in categories like Personal or Newsletters, worked out on your computer, and every category tells you why a mail ended up there.
- 🎣 **Scam warning** — a banner explains why a mail looks like phishing or a spoofed sender (mismatched names, failed SPF/DKIM/DMARC, lookalike domains, misleading links). Checked on your computer; nothing is moved or blocked for you.
- 🧹 **Inbox check & real unsubscribe** — see which newsletters you hardly read and which trackers were blocked; unsubscribing tries every way and checks that nothing else arrives. Spam and Trash show what's left in them, with a button to empty them.
- 📅 **Calendar & tasks** — month, week, day and agenda views with reminders, Google exports and webcal subscriptions, and due tasks right next to your events.
- 🌍 **Speaks your language** — English, Deutsch, Español, Français, Português, Русский, 中文.
- ✍️ **Writing mail** — high-priority send, a signature library shared across accounts, and an optional docked compose panel.
- 🌗 dark & light · 🔄 signed auto-updates · 💾 ZIP backup & restore · 📤 export all your mail as readable pages and original `.eml` files.

<p align="center">
  <img src="screenshots/compose.png" alt="Composing a message in Prudii Mail" width="760" />
</p>

## 🔐 I don't want your data

There's no server for your mail. The only thing that ever talks to `prudii.com` is the license check for the Team plan — and even then your emails never leave your machine.

- No server · no tracking · no telemetry
- External images blocked, tracking pixels stripped
- AI runs locally via Ollama — nothing leaves your network
- Direct IMAP/SMTP, and Gmail / Outlook through their official APIs — straight from your machine, no proxy in the middle

## ⬇️ Download

Download counts are in the badge at the top; every release is on the [Releases](https://github.com/sLuCHaa/prudii-app/releases) page. Grab it from the [website](https://prudii.com/#download) or the [Releases](https://github.com/sLuCHaa/prudii-app/releases/latest) page:

| Windows | macOS | Linux |
|:--:|:--:|:--:|
| `.exe` · `.msi` | `.dmg` — Apple Silicon **&** Intel | `.deb` · `.rpm` · `.AppImage` |

Installers are **signed & notarized**, and the app **updates itself**. It's free. An Android app is in the works but not released yet. If you like it, [sponsor me](https://github.com/sponsors/sLuCHaa). If you don't, get something else — no hard feelings.

## 🧠 Heads up — it's a hobby project

I build this in my spare time, on energy drinks and good vibes. There's no big company behind it. Everything for individuals is free — any number of accounts, snooze, templates, rules and local AI included. The only paid plan is **Team**, for organizations that want shared inboxes, a team address book and admin tools. This isn't one of those "free until you need it" things.

## 🛠️ Build it yourself

You'll need **Node.js 22**, **pnpm 12**, **Rust (stable)**, and the [Tauri 2 prerequisites](https://tauri.app/start/prerequisites/).

```bash
pnpm install
pnpm tauri dev      # dev mode (Vite + Rust backend)
pnpm tauri build    # production build / installer
pnpm bump 1.2.3     # sync the version across package.json, Cargo.toml, tauri.conf.json
```

> **Gmail OAuth secret** isn't in this repo. It's injected at compile time from `PRUDII_GOOGLE_CLIENT_SECRET` (env var or a git-ignored `src-tauri/.env.local`). Builds without it still compile — Gmail sign-in just won't work in that build.

## 🧩 Under the hood

- **Frontend** — React 19, TypeScript, Vite, Tailwind CSS 4, Zustand, TanStack Query, TipTap, i18next
- **Backend** — Rust, Tauri 2, SQLite + FTS5, Tokio, Lettre (SMTP), mail-parser
- **Updates** — cryptographically signed via the Tauri updater, published straight from GitHub Releases

## 🌑 Why "Prudii"?

*Prudii* is Mando'a for *shadow* — from the Mandalorian language. Just you and your inbox, in the shadows.

## 📄 License

The source is public so you can read it and confirm it does exactly what I say it does. It's **not** open source, though: look and build it for yourself, but no redistribution, no commercial use, and no ripping out the license check. Full terms in [LICENSE](LICENSE).

---

<p align="center"><sub>Built with Rust, Tauri, React, and too many energy drinks.</sub></p>
